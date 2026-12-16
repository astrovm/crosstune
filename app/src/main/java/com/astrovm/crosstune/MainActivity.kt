package com.astrovm.crosstune

import android.app.Activity
import android.app.ActivityManager
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.util.Log
import android.util.Rational
import android.app.UiModeManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ShortcutManager
import android.Manifest
import androidx.glance.appwidget.updateAll
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.textclassifier.TextClassifier
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.annotation.VisibleForTesting
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val chordWikiHost: ChordWikiHost by viewModels()

    /** Apps that name a song playing nearby, looked up again whenever the app comes back. */
    private var recognizers by mutableStateOf(emptyList<SongRecognizer>())

    /** The launcher's and share sheet's shortcuts, set as Recent changes and again in a language picked since. */
    private lateinit var shortcuts: AppShortcuts

    /** The language this screen was made in, so returning to it after picking another inside a cover makes it again. */
    private var language: String? = null

    private val viewModel: MainViewModel by viewModels {
        viewModelFactory {
            initializer {
                val client = httpClientFactory()
                val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
                // What songs kept offline need goes apart, where Android doesn't clear it to make room.
                val caches = mutableListOf<LookupCache>()
                fun cache(name: String, maxEntries: Int = LookupCache.MAX_ENTRIES) =
                    LookupCache(File(cacheDir, name), lookupDispatcher, maxEntries, pinnedFile = File(noBackupFilesDir, "$KEPT_OFFLINE_DIR/$name")).also(caches::add)
                // The widgets show Recent's covers: only one of those changing draws them, and changes in a row draw them once.
                val redraws = widgetRedraws(applicationContext, CoroutineScope(SupervisorJob() + Dispatchers.IO))
                val artwork = ArtworkLoader(
                    client,
                    networkDispatcher,
                    cacheDir = File(cacheDir, ARTWORK_DIR),
                    keptDir = File(noBackupFilesDir, "$KEPT_OFFLINE_DIR/$ARTWORK_DIR"),
                    // Old covers are asked about again out of sight, on Wi-Fi.
                    checks = CoverChecks(CoroutineScope(SupervisorJob() + Dispatchers.IO), applicationContext::unmeteredNetwork, CheckLimits.process) { url -> redraws.changed(url) }
                )
                // Left out of backups, so the tokens never leave the phone.
                val chatGpt = ChatGpt(client, File(noBackupFilesDir, "chatgpt.json"), packageName, ioDispatcher = networkDispatcher)
                val musicBrainz = MusicBrainz(
                    client,
                    version,
                    cache("musicbrainz.json", maxEntries = 1000),
                    musicBrainzTurn(applicationContext),
                    networkDispatcher,
                    gapMs = musicBrainzGapMs
                )
                // What ChatGPT said is kept, so a song read again asks nothing.
                val tutor = ChatGptTutor(
                    chatGpt,
                    cache("chatgpt_answers.json", maxEntries = 1000),
                    lines = cache("chatgpt_lines.json", maxEntries = 6000),
                    // The year and album come from MusicBrainz, which gives a song the same ones every time.
                    releaseOf = musicBrainz::release
                )
                // One of each, so SoundCloud's key is read once for both.
                val apis = ServiceApis(client, Locale.getDefault().country, networkDispatcher)
                // Skipping on from the end of a part of a long playlist plays the next part.
                val queue = playQueue(applicationContext)
                // The order songs up next were moved to, over the app's own.
                val order = queueOrder(applicationContext)
                val playback = order.ordering(queue.skipping(playbackFactory(applicationContext)))
                // What was found for songs is kept, so a playlist played again needs no lookups.
                // Signed in, ChatGPT picks a song named otherwise among the results when nothing matches by name.
                val matcher = ExactMatcher(
                    client, ioDispatcher = networkDispatcher, cache = cache("lookups.json"), apis = apis, pick = tutor::pickSong,
                    missingForMs = MISSING_FOR_MS, spotifyArtist = musicBrainz::spotifyArtist, artistAliases = musicBrainz.matcherArtistAliases,
                    linkedArtistIsrcs = musicBrainz::linkedArtistIsrcs
                )
                MainViewModel(
                    LinkResolver(client, networkDispatcher, apis),
                    matcher,
                    LyricsFinder(
                        client,
                        version,
                        networkDispatcher,
                        busyPauseMs = lyricsBusyPauseMs,
                        matching = lyricsMatchingDispatcher ?: Dispatchers.Default.limitedParallelism(1),
                        cache = cache("lyrics.json", maxEntries = 300),
                        youTubeMusicSong = { song -> matcher.find(MusicService.YOUTUBE_MUSIC, song)?.substringAfter("watch?v=", "")?.ifEmpty { null } }
                    ),
                    SongSearcher(client, ioDispatcher = networkDispatcher),
                    playback,
                    appPreferences(),
                    LinkInterception(applicationContext),
                    artwork,
                    hearingFactory?.invoke().let { hearing ->
                        PlayingFirst(playback, hearing ?: SongListener(microphoneFactory(), Shazam(client, ioDispatcher = networkDispatcher)), hearing ?: SongListener(playedHearing(this@MainActivity), Shazam(client, ioDispatcher = networkDispatcher)))
                    },
                    systemDispatcher,
                    listenAlongPauseMs,
                    quietPauseMs = quietPauseMs,
                    now = clock,
                    // Each line translated is kept, so a song read again needs no translating.
                    translator = Translator(client, cache("translations.json"), networkDispatcher),
                    // Read each time, from the app rather than this screen, which a language change replaces.
                    translationLanguage = {
                        Translator.languageOf(AppLanguage.current(applicationContext)?.let(Locale::forLanguageTag) ?: Locale.getDefault())
                    },
                    chatGpt = chatGpt,
                    tutor = tutor,
                    // Each song's chords are kept, so a song played again needs no lookup.
                    chordFinder = ChordFinder(
                        client,
                        networkDispatcher,
                        cache = cache("chords.json", maxEntries = 300),
                        chordWiki = chordWikiHost,
                        debugLogging = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0,
                        misses = cache("chord_misses.json", maxEntries = 300)
                    ),
                    lyricsLanguage = lyricsLanguageFactory?.invoke() ?: AndroidLyricsLanguage(applicationContext),
                    oneTap = OneTapSetup(applicationContext, shellFactory()),
                    // Each song's sung readings are kept, so a song read again needs no lookup.
                    sungReadings = SungReadings(client, cache("sung_readings.json", maxEntries = 300), networkDispatcher),
                    uniDic = uniDicFactory(applicationContext, client),
                    updates = UpdateChecker(
                        client, appPreferences(), version
                    ).takeIf { checksForUpdates(applicationContext) },
                    mayCalibrate = { checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED },
                    mayCapture = { Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && PlaybackCapture.allowed(applicationContext) },
                    coverSound = CapturedCoverSound(applicationContext),
                    singing = singingFactory(applicationContext, client),
                    reminders = remindersFactory(applicationContext),
                    reports = ReportSender(
                        client, version, lookupDispatcher,
                        ReportSender.urlFor(applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0, systemProperty("debug.crosstune.report_url"))
                    ),
                    reportPaceMs = reportPaceMs,
                    microphoneAccess = { microphoneAccess(applicationContext) },
                    phone = phoneFactory(applicationContext),
                    // The words of the songs shown lately, so they show at once after the app's closed too.
                    keptOnDisk = LookupCache(File(cacheDir, "kept_words.json"), lookupDispatcher, maxEntries = MainViewModel.KEPT_SONGS),
                    // What was heard of songs whose words have no timing, so they're timed from the start when played again.
                    heardUntimed = LookupCache(File(cacheDir, "heard_untimed.json"), lookupDispatcher, maxEntries = MainViewModel.KEPT_SONGS),
                    heardReadings = HeardReadingStore(cache("heard_readings.json", maxEntries = MainViewModel.KEPT_SONGS)),
                    lookAhead = lookAheadLyrics,
                    playQueue = queue,
                    queueOrder = order,
                    sleepTimer = sleepTimer(applicationContext),
                    cast = castSender(applicationContext),
                    qobuzNumbers = qobuzNumbers(applicationContext, matcher),
                    offline = OfflineSongs(File(noBackupFilesDir, "$KEPT_OFFLINE_DIR/songs.json"), caches, artwork, lookupDispatcher),
                    newLinePlayer = { linePlayerFactory(applicationContext) },
                    practiceClockLog = PracticeClockLog.of(applicationContext),
                    sweepStaleDownloads = {
                        UniDic.sweepStale(File(noBackupFilesDir, "unidic"))
                        WhisperModel.sweepStale(File(noBackupFilesDir, "whisper"))
                    }
                )
            }
        }
    }

    /** Set while the words float over other apps in a window of their own, which keeps listening along. */
    private var floatingOverApps by mutableStateOf(false)

    /** Whether this screen asked to cover another app, until it's closed or let go. */
    private var coverUp = false

    /** Set when the words floated as this screen came back in sight, till it's touched: a link it only hands on floats them again. */
    private var floatedWhenBack = false

    /** What the words floating in their own window show and do, all from here. */
    private val floatingHost = object : FloatingHost {
        override val state get() = viewModel.uiState
        override val dark get() = when (viewModel.uiState.theme) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.SYSTEM -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }
        override fun toggleListening() = when {
            viewModel.uiState.listeningAlong -> viewModel.stopListeningAlong()
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> viewModel.listenAlong()
            // The microphone is asked for here, in sight, once back.
            else -> {
                listenAlongWhenBack = true
                startActivity(Intent(this@MainActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
        }
        override val actions get() = screenActions()
        override fun playPause() = viewModel.playPause()
        override fun update(options: FloatingOptions, save: Boolean) = viewModel.setFloating(options, save)
        override fun closed() {
            coverUp = false
            floatingOverApps = false
            viewModel.uncover()
            viewModel.pauseListeningAlong()
            viewModel.pauseFollowingNext()
        }
    }

    /** Set while away in Android's settings to allow it, so the words float once back, if it was. */
    private var floatOnceAllowed = false

    /**
     * Words over other apps that are locked are unlocked from their notification, which Android 13
     * asks about first; asked or not, they float after.
     */
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { floatNow() }

    /**
     * Signing in with ChatGPT asks for notifications first on Android 13: without them, phones like
     * Xiaomi's freeze Crosstune once the browser's open, keep-alive service and all, and the sign-in
     * waits until Crosstune's opened again. Asked or not, it signs in after.
     */
    private val signInNotificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { signInWithChatGpt() }

    /**
     * Reminders of due cards ask for notifications when their bell is tapped. Turned down for good,
     * Android won't ask again, so the bell goes to its settings instead.
     */
    private val reminderPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) remindersOn()
        else if (!shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
            appPreferences().edit().putBoolean(KEY_REMINDER_DENIED, true).apply()
        }
    }

    /** Set while away in Android's settings to allow reminders, so they're on once back, if they were. */
    private var remindOnceAllowed = false

    /**
     * Coming back after a music app covered Crosstune needs a notification when it may not show over
     * other apps. Asked once, before the app is left. Turned down, Back still returns.
     * What was tapped runs once that has been asked about, so the music app doesn't cover the question.
     */
    private var afterReturnAsk: (() -> Unit)? = null

    private val returnNotificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) dismissReturnToCard()
        val next = afterReturnAsk
        afterReturnAsk = null
        next?.invoke()
    }

    /**
     * Plays the song, once the way back has been asked about.
     * On a TV that still can't cover the app, Play only shows how to allow that, and does not leave.
     */
    private fun playOrReturn() {
        val showHowToCover = viewModel.uiState.phone == Phone.TV && !viewModel.uiState.canFloatOverApps
        if (showHowToCover) viewModel.playResult() else askToReturn { viewModel.playResult() }
    }


    /** Asks for that notice while this screen is still in front, then does [then]. A second tap waits with the first. */
    private fun askToReturn(then: () -> Unit) {
        if (afterReturnAsk != null) return
        afterReturnAsk = then
        if (!askToReturnToCard { returnNotificationPermission.launch(it) }) {
            afterReturnAsk = null
            then()
        }
    }

    /** Set when the floating words' microphone was tapped without it allowed, to ask once back in sight. */
    private var listenAlongWhenBack = false

    /**
     * What the microphone is for: listening for a song, maybe for its words, listening along with the
     * words, visuals that move with what plays, or nothing yet, just allowed.
     */
    private enum class MicrophoneFor { LISTEN, LISTEN_FOR_LYRICS, LISTEN_ALONG, VISUALS, ALLOW }

    /** What asked for the microphone, kept should the screen be made again while Android asks, e.g. turned. */
    private var afterMicrophone = MicrophoneFor.LISTEN

    /**
     * Asked on the first listen, or when lyrics first open; turned down, the error offers Android's
     * settings for Crosstune. Turned down for good, Android won't ask again, so the steps show how instead.
     */
    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            appPreferences().edit().putBoolean(KEY_MICROPHONE_DENIED, true).apply()
        }
        viewModel.refreshMicrophone()
        if (granted) listenFor(afterMicrophone) else if (afterMicrophone != MicrophoneFor.ALLOW) viewModel.showError(AppError.MICROPHONE)
    }

    /** Set when launched to read the clipboard, which Android only allows once the window has focus. */
    private var pendingClipboardRead = false

    companion object {
        /** Memory a phone needs, at least, to hear the words sung: the model takes about 100 MB while it listens. */
        const val SINGING_MEMORY = 3L * 1024 * 1024 * 1024

        const val ACTION_PASTE_FROM_CLIPBOARD = "com.astrovm.crosstune.action.PASTE_FROM_CLIPBOARD"

        /** The unexported alias the tile and launcher shortcut use, so only they can trigger a clipboard read. */
        const val PASTE_ALIAS = "com.astrovm.crosstune.PasteFromClipboard"
        /** The widget's ▶: opens a Recent song in the user's app, like Recent's own ▶. */
        const val ACTION_OPEN_RECENT = "com.astrovm.crosstune.action.OPEN_RECENT"
        /** Listens for a song playing nearby, from the widget. */
        const val ACTION_LISTEN = "com.astrovm.crosstune.action.LISTEN"
        /** The unexported alias the widget listens through, so no other app can make Crosstune listen. */
        const val LISTEN_ALIAS = "com.astrovm.crosstune.ListenForSong"
        /** Practises what's due, from a reminder. */
        const val ACTION_PRACTISE = "com.astrovm.crosstune.action.PRACTISE"
        /** The unexported alias reminders open through, so no other app can start a session, which moves the music app. */
        const val PRACTISE_ALIAS = "com.astrovm.crosstune.PractiseDue"
        /** On a listen, opens the words of the song as soon as it's named, and keeps listening along. */
        const val EXTRA_LYRICS = "com.astrovm.crosstune.extra.LYRICS"

        /** Listens for the song playing nearby and shows its words, as the widget's and tile's Lyrics do. */
        fun lyricsIntent(context: Context): Intent = Intent(ACTION_LISTEN).setClassName(context, LISTEN_ALIAS).putExtra(EXTRA_LYRICS, true)

        /** On a link, shows it here first, as the widget's songs do when tapped. */
        const val EXTRA_SHOW_SONG = "com.astrovm.crosstune.extra.SHOW_SONG"


        /** Set once Android 13 has asked about notifications for floating words, so it isn't asked again. */
        private const val KEY_ASKED_NOTIFICATIONS = "asked_floating_notifications"
        /** Set once the microphone was asked for as lyrics opened, so they don't ask every time. */
        private const val KEY_ASKED_MICROPHONE = "asked_microphone"
        /** Set when the microphone was turned down for good, so Android won't ask again until it's allowed in settings. */
        private const val KEY_MICROPHONE_DENIED = "microphone_denied"

        /** Set when notifications were turned down for good, for reminders, so Android won't ask again until they're allowed in settings. */
        private const val KEY_REMINDER_DENIED = "reminder_notifications_denied"

        /** Set once Android's alarms and reminders page was opened for a reminder, so it's asked once. */
        private const val KEY_ASKED_EXACT_ALARMS = "reminder_exact_alarms_asked"

        /** Whether the microphone may be used, Android still asks for it, or it's turned down for good. */
        private fun microphoneAccess(context: Context): MicAccess = when {
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> MicAccess.ALLOWED
            context.appPreferences().getBoolean(KEY_MICROPHONE_DENIED, false) -> MicAccess.DENIED
            else -> MicAccess.ASKABLE
        }
        /** When the last clip Crosstune looked at, or copied itself, was copied. */
        private const val KEY_CLIP_SEEN = "clip_seen_at"
        /** How long after it's copied a link counts as just copied. */
        private const val FRESH_COPY_MS = 10 * 60 * 1000L

        /** Only a new copy made in the last ten minutes is offered on return to Crosstune. */
        internal fun isFreshCopy(copiedAt: Long, lastSeen: Long, now: Long): Boolean =
            copiedAt > lastSeen && now - copiedAt in 0..FRESH_COPY_MS

        /** Where the widget is drawn again, outliving the screen that asked. */
        private val widgetUpdates = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)

        /** How long an app may wait to be opened, while Crosstune is out of sight, before it's not. */
        private const val STALE_OPEN_MS = 60_000L

        /** How long a song not found somewhere stays not found there, before it's looked for again. */
        private const val MISSING_FOR_MS = 30 * 60 * 1000L

        /** How long a lookup for Crosstune's own queue has, there being no screen waiting on it. */
        private const val QUEUE_LOOKUP_MS = 15_000L
        private const val STATE_PENDING_CLIPBOARD_READ = "pending_clipboard_read"
        private const val STATE_MICROPHONE_FOR = "microphone_for"
        private const val STATE_INCOMING_LINK = "incoming_link"

        /** The navigation bar's scrims, as Android's own edge-to-edge default draws them. */
        private val LIGHT_SCRIM = android.graphics.Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
        private val DARK_SCRIM = android.graphics.Color.argb(0x80, 0x1b, 0x1b, 0x1b)

        @VisibleForTesting
        internal var httpClientFactory: () -> OkHttpClient = ::httpClient

        /**
         * ChordWiki's pages. The phone's web view reads them. A test answers instead, and still
         * does not solve a check a person has to do.
         */
        @VisibleForTesting
        internal var chordWikiFactory: (Activity) -> ChordWikiPages = { activity -> ChordWikiBrowser(activity) }

        /** Where Android is asked about apps and links; tests run it in step with the screen. */
        @VisibleForTesting
        internal var systemDispatcher: CoroutineDispatcher = Dispatchers.Default

        /** Where what's found for songs is read and written; tests do it in step with the screen. */
        @VisibleForTesting
        internal var lookupDispatcher: CoroutineDispatcher = Dispatchers.IO

        /**
         * Where songs, their words and covers are asked for online. A test with a client that answers at once runs
         * them in step with the screen, so a wait on what they found never races threads of their own.
         */
        @VisibleForTesting
        internal var networkDispatcher: CoroutineDispatcher = Dispatchers.IO

        /** Where lyrics answers and their timing are compared; tests keep that work in step with the screen. */
        @VisibleForTesting
        internal var lyricsMatchingDispatcher: CoroutineDispatcher? = null

        /** The apps that refused repeating the song, one for every playback source while Crosstune runs. */
        private val repeatOneRefusals = RepeatOneRefusals()

        /** A playback source of the phone's media sessions, sharing what's learned of them with the others. */
        internal val sessionPlayback: (Context) -> PlaybackSource = { MediaSessionPlayback(it, repeatOneRefusals = repeatOneRefusals) }

        /** What music apps are playing, which a song's timed words follow. */
        @VisibleForTesting
        internal var playbackFactory: (Context) -> PlaybackSource = sessionPlayback

        /** The small YouTube player a card's line plays in when its music app can't move to the line. */
        @VisibleForTesting
        internal var linePlayerFactory: (Context) -> LinePlayer = ::YouTubeLinePlayer

        /** The TVs the phone casts to; tests have fakes, and a build without Google Play Services has none. */
        @VisibleForTesting
        internal var castSenderFactory: (Context) -> CastSender = ::platformCastSender

        /** What a phone casting to this TV is answered by. */
        @VisibleForTesting
        internal var castReceiverFactory: (Context) -> CastReceiver = ::platformCastReceiver

        private var castSender: Pair<Context, CastSender>? = null
        private var castReceiver: Pair<Context, CastReceiver>? = null

        /** One for the whole app, as Google Cast keeps one session however the screen is made again. */
        internal fun castSender(context: Context): CastSender {
            val app = context.applicationContext
            castSender?.takeIf { it.first === app }?.let { return it.second }
            return castSenderFactory(app).also { castSender = app to it }
        }

        internal fun castReceiver(context: Context): CastReceiver {
            val app = context.applicationContext
            castReceiver?.takeIf { it.first === app }?.let { return it.second }
            return castReceiverFactory(app).also { castReceiver = app to it }
        }

        /** A service that belongs to the app rather than an activity that might be made again. */
        private class AppInstance<T : Any>(private val leave: (T) -> Unit) {
            private var current: Pair<Context, T>? = null

            fun get(context: Context, create: (Context) -> T): T {
                val app = context.applicationContext
                current?.takeIf { it.first === app }?.let { return it.second }
                // A different app, as each test makes, must not keep any of the old one's work.
                current?.second?.let(leave)
                return create(app).also { current = app to it }
            }
        }

        private val playQueue = AppInstance(PlayQueue::stop)

        /**
         * Crosstune's own queue, playing a long playlist through: one for the whole app, as it outlives
         * the screen, started again by [NowPlayingListener] after Android stops Crosstune.
         */
        internal fun playQueue(context: Context): PlayQueue = playQueue.get(context) { app ->
            // Its own lookups, as it may play on with no screen to share them with.
            val client = httpClientFactory()
            val musicBrainz = MusicBrainz(
                client,
                app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty(),
                LookupCache(File(app.cacheDir, "queue_musicbrainz.json"), lookupDispatcher, maxEntries = 1000),
                musicBrainzTurn(app),
                networkDispatcher,
                gapMs = musicBrainzGapMs
            )
            // Given longer than a screen's lookups, as nobody waits on them: a new Spotify song's artist, looked up
            // on MusicBrainz first, took over the 5 seconds, and the song was left out of the list.
            val matcher = ExactMatcher(
                client, ioDispatcher = networkDispatcher, cache = LookupCache(File(app.cacheDir, "queue_lookups.json"), lookupDispatcher),
                missingForMs = MISSING_FOR_MS, timeoutMs = QUEUE_LOOKUP_MS, spotifyArtist = musicBrainz::spotifyArtist,
                artistAliases = musicBrainz.matcherArtistAliases
            )
            PlayQueue(
                playbackFactory(app),
                { service, tracks -> matcher.youtubeQueue(service, tracks) {} },
                matcher::find,
                File(app.noBackupFilesDir, "play_queue.json"),
                CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
                lookupDispatcher,
                app::hasApp,
                { app.appPreferences().getBoolean(MainViewModel.KEY_WAKES_FOR_NEXT_SONG, false) }
            )
        }

        /** The app's turn at MusicBrainz, and the app it's for. */
        private var musicBrainzTurn: Pair<Context, MusicBrainz.Turn>? = null

        /**
         * One for the whole app, so its lookups and its queue's keep to MusicBrainz's one a second together.
         * Another app, as each test makes, gets its own: one the last app left asking holds none of its lookups up.
         */
        internal fun musicBrainzTurn(context: Context): MusicBrainz.Turn {
            val app = context.applicationContext
            musicBrainzTurn?.takeIf { it.first === app }?.let { return it.second }
            return MusicBrainz.Turn().also { musicBrainzTurn = app to it }
        }

        private val queueOrder = AppInstance(QueueOrder::off)

        /** The order songs up next were moved to, the app's rather than a screen's, so it keeps it with Crosstune closed too. */
        internal fun queueOrder(context: Context): QueueOrder = queueOrder.get(context) { app ->
            QueueOrder(playbackFactory(app), CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
        }

        private val sleepTimer = AppInstance(SleepTimer::off)

        /** The sleep timer, the app's rather than a screen's, so it pauses with Crosstune closed too. */
        internal fun sleepTimer(context: Context): SleepTimer = sleepTimer.get(context) { app ->
            SleepTimer(playbackFactory(app), CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
        }

        private var qobuzNumbers: Pair<Context, QobuzNumbers>? = null

        /** What tries Qobuz's other number, the app's rather than a screen's, as the screen closes as it opens a song. */
        internal fun qobuzNumbers(context: Context, matcher: ExactMatcher): QobuzNumbers {
            val app = context.applicationContext
            qobuzNumbers?.takeIf { it.first === app }?.let { return it.second }
            // One made for another app, as each test makes, is done with.
            qobuzNumbers?.second?.off()
            return QobuzNumbers(playbackFactory(app), matcher::otherQobuzLink, app::hasApp, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
                .also { qobuzNumbers = app to it }
        }

        /**
         * Has the Recent widget drawn again, away from the screen; a test counts it, as Robolectric has no launcher to
         * draw it in.
         */
        @VisibleForTesting
        internal var redrawRecentWidget: (Context) -> Unit = ::redrawWidget

        /** Draws the Recent widget again, away from the screen. */
        internal fun redrawWidget(context: Context) {
            widgetUpdates.launch { CrosstuneWidget().updateAll(context) }
        }

        /** Whether a song's lyrics are looked up as its card shows; off where a test counts what's asked. */
        @VisibleForTesting
        internal var lookAheadLyrics: Boolean = true

        /** How long MusicBrainz is left between requests; tests don't wait. */
        @VisibleForTesting
        internal var musicBrainzGapMs: Long = MusicBrainz.ASK_GAP_MS

        /** How long lyrics wait before asking a busy LRCLIB again; tests don't wait. */
        @VisibleForTesting
        internal var lyricsBusyPauseMs: Long = LYRICS_BUSY_PAUSE_MS

        /** How long reports owed wait between each other; tests don't wait. */
        @VisibleForTesting
        internal var reportPaceMs: Long = MainViewModel.REPORT_PACE_MS

        /** How long listening along waits between songs heard; tests don't wait. */
        @VisibleForTesting
        internal var listenAlongPauseMs: Long = MainViewModel.LISTEN_ALONG_PAUSE_MS

        /** How long listening along first rests after hearing nothing; tests don't wait. */
        @VisibleForTesting
        internal var quietPauseMs: Long = MainViewModel.LISTEN_ALONG_PAUSE_MS

        /** The clock a song's place is kept on, so a test can hold it still at the millisecond it checks. */
        @VisibleForTesting
        internal var clock: () -> Long = SystemClock::elapsedRealtime

        /** Whether this copy looks for a newer Crosstune, so a test can say. */
        @VisibleForTesting
        internal var checksForUpdates: (Context) -> Boolean = ::looksForUpdates

        /** What hears songs nearby, when a test stands in for the microphone and Shazam both. */
        @VisibleForTesting
        internal var hearingFactory: (() -> SongHearing)? = null

        @VisibleForTesting
        internal var microphoneFactory: () -> Microphone = { AudioRecordMicrophone() }

        @VisibleForTesting
        /** What draws the visuals behind the words; replaced in tests, which have no GPU or native library. */
        internal var milkdropFactory: (Context) -> Milkdrop = ::NativeMilkdrop

        /** The phone's sound, one tap shared by whatever hears it: the visuals, Shazam and the singing. */
        internal val phoneSound = SharedSoundTap { OutputMixTap.open() }

        @VisibleForTesting
        /** What the visuals, Shazam and the singing hear the phone play through. */
        internal var soundTapFactory: () -> SoundTap? = phoneSound::open

        @VisibleForTesting
        /** What hears music apps' own sound cleanly, once Shizuku or root allowed it, before the visuals' tap. */
        internal var cleanSoundFactory: (Context) -> Microphone? = ::PlaybackCapture

        /**
         * How Shazam and the singing each hear what a music app plays: its own sound when it lets that be
         * heard, else the visuals' tap. One recipe for both, and for `CaptureCheck`, which measures it on a phone.
         */
        internal fun playedHearing(context: Context): Microphone =
            CleanFirst(cleanSoundFactory(context), PlayedSound(soundTapFactory, context.appPreferences()))

        /**
         * What hears the words sung in what the phone plays: whisper.cpp's model, fetched once on an
         * unmetered network into files kept out of backups. None on a phone with little memory, e.g. a
         * TV's 2 GB, where it would push the music app out.
         */
        @VisibleForTesting
        internal var singingFactory: (Context, OkHttpClient) -> SingingHearing? = { context, client -> singingHearing(context, client, playedHearing(context)) }

        /** What hears the words sung in what [sound] brings: see [singingFactory]. */
        @VisibleForTesting
        internal fun singingHearing(context: Context, client: OkHttpClient, sound: Microphone): SingingHearing? {
            val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(it) }
            val model = whisperModel(context, client)
            return SingingListener(
                sound,
                model::ready,
                NativeWhisper::open,
                fetch = model::fetchAnyway,
                keepTo = context.cacheDir.takeIf { Log.isLoggable(TIMING_LOG, Log.DEBUG) },
                fetchIfAllowed = model::file
            ).takeIf { memory.totalMem >= SINGING_MEMORY }
        }

        /** UniDic, fetched once on an unmetered network into files kept out of backups; a test may have none. */
        @VisibleForTesting
        internal var uniDicFactory: (Context, OkHttpClient) -> UniDic? = ::uniDic

        /** The speech model, in files kept out of backups, fetched only on a network that costs no data: it's about 32 MB. */
        @VisibleForTesting
        internal fun whisperModel(context: Context, client: OkHttpClient) =
            WhisperModel(client, File(context.noBackupFilesDir, "whisper"), mayFetch = context::onUnmeteredNetwork)

        /** UniDic, in files kept out of backups, fetched only on a network that costs no data: it's about 46 MB. */
        @VisibleForTesting
        internal fun uniDic(context: Context, client: OkHttpClient) =
            UniDic(client, File(context.noBackupFilesDir, "unidic"), mayFetch = context::onUnmeteredNetwork)

        /** Has every widget read its covers again, once one changed, running or not; a test may count. */
        @VisibleForTesting
        internal var widgetsUpdater: suspend (Context) -> Unit = { context -> CrosstuneWidget.updateAllWidgets(context) }

        /** How long after the last cover that changed the widgets draw again, so a playlist's covers found changed in a row draw them once. */
        private const val WIDGET_REDRAW_WAIT_MS = 2_000L

        /** What draws the widgets again, in [scope], for a cover that changed on disk: only one of Recent's, and once for changes in a row. */
        @VisibleForTesting
        internal fun widgetRedraws(context: Context, scope: CoroutineScope) =
            WidgetRedraws(scope, shows = { url -> recentShows(context, url) }, waitMs = WIDGET_REDRAW_WAIT_MS) { widgetsUpdater(context) }

        /** Whether the widgets show the cover at [url]: it's one of Recent's. */
        private suspend fun recentShows(context: Context, url: String): Boolean = withContext(Dispatchers.IO) {
            HistoryStore(context.appPreferences()).load().any { it.metadata.artworkUrl == url }
        }

        /** Whether the phone reaches the internet, as Android says, unless a test says. */
        @VisibleForTesting
        internal var connectionFactory: (Context) -> Connection = ::AndroidConnection

        /** What tells which language a song's words are in, when a test stands in for Android. */
        @VisibleForTesting
        internal var lyricsLanguageFactory: (() -> LyricsLanguage)? = null

        /** Where setup in one tap runs its commands: Shizuku, or else root, unless a test stands in for them. */
        @VisibleForTesting
        internal var shellFactory: () -> List<Shell> = { listOf(ShizukuShell(), RootShell()) }

        /** What asks cards due back, on the clock that's on the wall; tests set the clock. */
        @VisibleForTesting
        internal var remindersFactory: (Context) -> PracticeReminders = { PracticeReminders(it) }

        /** The kind of phone, whose settings pages the steps to fix things show. */
        @VisibleForTesting
        internal var phoneFactory: (Context) -> Phone = {
            Phone.of(Build.MANUFACTURER, Build.BRAND, tv = it.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        language = AppLanguage.current(this)
        chordWikiHost.attach(this, chordWikiFactory)
        enableEdgeToEdge()
        // Before the intent is handled, as it may be a phone's cast, which only a receiver that has started takes.
        // A TV answers the phones that cast to it, and tells them what it plays.
        if (phoneFactory(applicationContext) == Phone.TV) {
            viewModel.startCastReceiver(castReceiver(applicationContext))
        }
        pendingClipboardRead = savedInstanceState?.getBoolean(STATE_PENDING_CLIPBOARD_READ) == true
        savedInstanceState?.getString(STATE_MICROPHONE_FOR)?.let { kept -> MicrophoneFor.entries.firstOrNull { it.name == kept } }?.let { afterMicrophone = it }
        val incomingLink = savedInstanceState?.getString(STATE_INCOMING_LINK)
        when {
            savedInstanceState == null -> handleIntent(intent)
            // After a configuration change the ViewModel already holds this intent's result or request.
            // After Android ends the process in the background it doesn't, so look the link up again.
            incomingLink != null && !viewModel.uiState.handlingIncomingLink -> viewModel.resolveIncoming(incomingLink)
        }

        // Made here, not when first used: that can be while a screen's drawn, too late to make the view model.
        shortcuts = AppShortcuts(applicationContext, viewModel.artwork::load)
        // What plays is watched while the screen is in sight, including when words cover another app.
        // Floating radio words also need fresh queue text, even while this activity is stopped.
        lifecycleScope.launch {
            val lyricsInSight = snapshotFlow { viewModel.uiState.coveringApp || (floatingOverApps && viewModel.followingRadioLyrics) }
            combine(lifecycle.currentStateFlow, lyricsInSight) { state, inSight ->
                inSight || state.isAtLeast(Lifecycle.State.RESUMED)
            }.distinctUntilChanged().collectLatest { inSight -> if (inSight) viewModel.watchPlayingNow() }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { connectionFactory(applicationContext).online().collect(viewModel::connectionChanged) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { connectionFactory(applicationContext).unmetered().collect(viewModel.offlineKeeping::unmeteredChanged) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Android limits how often a background app may change shortcuts, so only while shown.
                // Converted links saved on an entry don't change its shortcut, so they don't restart it.
                snapshotFlow { shortcutsOf(viewModel.uiState) }
                    .filterNotNull()
                    .distinctUntilChanged()
                    .collectLatest { (recent, entries, app) -> shortcuts.update(recent, entries, app) }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // The widget shows all of Recent, drawn again even once Crosstune closes, e.g. right after opening a
                // link shared from another app, or once a song far down is named again (Issue #1415). It reads Recent
                // itself and nothing Android says about apps, so it waits for nothing.
                snapshotFlow { viewModel.uiState.history.map { it.copy(destinationLinks = emptyMap()) } }
                    .distinctUntilChanged()
                    .collectLatest { redrawRecentWidget(applicationContext) }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.effects.collect { effect ->
                    when (effect) {
                        // Asked long ago, e.g. before Crosstune was left, it's no longer what the user is after.
                        is Effect.Open -> if (SystemClock.elapsedRealtime() - effect.atMs <= STALE_OPEN_MS) open(effect) else effect.qobuz?.started(false)
                        is Effect.Show -> show(effect)
                        Effect.RecognizeElsewhere -> recognizers.firstOrNull { !it.listensHere }?.let { tryStartActivity(it.intent) }
                        Effect.ChooseTv -> castSender(applicationContext).chooseTv(this@MainActivity)
                        Effect.ShowTv -> castSender(applicationContext).showTv(this@MainActivity)
                        is Effect.Share -> {
                            startActivity(shareChooser(effect.url))
                            finish()
                        }
                    }
                }
            }
        }

        // Out of sight too: a song's app opens over Crosstune, which then covers it, and comes out from under it once let go.
        lifecycleScope.launch {
            snapshotFlow { viewModel.uiState.coveringApp }.collect { if (it) cover() else if (coverUp) letGo() }
        }
        // Lines let go, or a kind of card turned off, may leave a reminder showing with nothing due.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                snapshotFlow { viewModel.uiState.run { savedLines to cardTypes } }.collect { viewModel.clearReminderIfNoneDue() }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                snapshotFlow { viewModel.uiState.lyricsFor != null }.distinctUntilChanged().collect { open -> if (open) askMicrophoneOnce() }
            }
        }

        setContent {
            val theme = viewModel.uiState.theme
            val dark = if (theme == ThemeMode.DARK) true else if (theme == ThemeMode.LIGHT) false else isSystemInDarkTheme()
            // The bars' icons follow the app's look, which may not be the phone's.
            LaunchedEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM) { dark }
                )
            }
            CrosstuneTheme(darkTheme = dark, palette = viewModel.uiState.palette, pureBlack = viewModel.uiState.pureBlack) {
                CrosstuneScreen(
                    state = viewModel.uiState,
                    actions = screenActions()
                )
            }
        }
    }

    /** Everything Crosstune's screens do, whether in sight or covering another app. */
    private fun screenActions() = ScreenActions(
        onUrlChange = viewModel::onUrlChange,
        onResolve = viewModel::resolveTypedInput,
        onPaste = { viewModel.pasteLink(clipboardText()) },
        recognizers = recognizers,
        recognizer = recognizers.firstOrNull(),
        onRecognize = { if (it.listensHere) listen() else tryStartActivity(it.intent) },
        onLyricsNow = { withMicrophone(MicrophoneFor.LISTEN_FOR_LYRICS) },
        onStopListening = viewModel::stopListening,
        onOpenMicrophoneSettings = { openAppInfo() },
        onClear = viewModel::clear,
        onRetry = { if (viewModel.retryListens) listen() else viewModel.retry() },
        onOpen = { viewModel.openResult() },
        onPlayResult = { playOrReturn() },
        onClosePlayer = viewModel::closePlayer,
        onPlayerOpenApp = viewModel::openPlayerApp,
        onPlayerOpenWith = viewModel::playerOpenWith,
        onPlayerMenu = viewModel::playerMenu,
        onCast = viewModel::cast,
        onPlayerPlayPause = viewModel::playerPlayPause,
        onPlayerSkip = viewModel::playerSkip,
        onPlayerShuffle = viewModel::playerShuffle,
        onPlayerRepeat = viewModel::playerRepeat,
        onPlayerLike = viewModel::playerLike,
        onPlayerPlayQueued = viewModel::playerPlayQueued,
        onPlayerPlayLater = viewModel::playerPlayLater,
        onPlayerMoveQueued = viewModel::playerMoveQueued,
        onPlayerCard = viewModel::playerCard,
        onPlayerSleep = viewModel::playerSleep,
        onPlayerSleepOff = viewModel::playerSleepOff,
        onPlayerSeek = viewModel::playerSeek,
        onPlayerLyrics = viewModel::playerLyrics,
        onOpenWith = { destination -> viewModel.openResult(destination, finishAfterOpen = true) },
        onOpenOriginal = viewModel::openOriginal,
        onDismissPicker = viewModel::dismissDestinationPicker,
        onShowLyrics = viewModel::showLyrics,
        onSeekLyrics = viewModel::seekLyrics,
        onSyncLine = viewModel::syncLine,
        onPlayPause = viewModel::playPause,
        onSkipSong = viewModel::skipSong,
        onNudgeSync = viewModel::nudgeSync,
        onResetSync = viewModel::resetSync,
        onSendReport = viewModel::sendReport,
        onCloseReport = viewModel::closeReport,
        onReportReading = viewModel::reportReading,
        onAllowAutoReports = viewModel::allowAutoReports,
        onCloseAutoReportOffer = viewModel::closeAutoReportOffer,
        onFetchSingingModel = viewModel::fetchSingingModel,
        onCloseSingingModel = viewModel::closeSingingModel,
        onReadingsChange = viewModel::setReadings,
        onRomanizedChange = viewModel::setRomanized,
        onRomajiTypedChange = viewModel::setRomajiTyped,
        onKatakanaAsHiraganaChange = viewModel::setKatakanaAsHiragana,
        onCardTypesChange = viewModel::setCardTypes,
        onTranslationChange = viewModel::setTranslation,
        onChordsChange = viewModel::setChords,
        onRetryTranslation = viewModel::retryTranslation,
        onRetryChords = viewModel::retryChords,
        onToggleSavedLine = viewModel::toggleSavedLine,
        onLookUpWord = viewModel.tutoring::lookUpWord,
        onExplainLine = viewModel.tutoring::explainLine,
        onStartPractice = { viewModel.startPractice() },
        onPractiseSong = { viewModel.uiState.lyricsFor?.let { viewModel.startPractice(it) } },
        onPractiseSongOf = { song -> viewModel.startPractice(song) },
        onReadCardAs = viewModel::readCardAs,
        onTurnPractice = viewModel::turnPractice,
        onGradePractice = viewModel::gradePractice,
        onStopPractice = viewModel::stopPractice,
        linePlayerView = viewModel::linePlayerView,
        onReplayLine = viewModel::replayLine,
        onBackToBefore = viewModel::backToBefore,
        onChooseLines = viewModel::chooseLines,
        onKeepAgain = viewModel::keepAgain,
        onAskAboutLine = viewModel.tutoring::askAboutLine,
        onExplainSong = viewModel.tutoring::explainSong,
        onAskAboutSong = viewModel.tutoring::askAboutSong,
        onWordsAsChange = viewModel::setWordsAs,
        onFindWordsToKnow = viewModel.tutoring::findWordsToKnow,
        onToggleSavedWord = viewModel.tutoring::toggleSavedWord,
        onAboutArtist = viewModel.tutoring::aboutArtist,
        onSongsLike = viewModel::songsLike,
        onFindExamples = viewModel.tutoring::findExamples,
        onOpenNamedSong = viewModel::openNamedSong,
        onPlaylistFromSearch = viewModel::playlistFromSearch,
        onDismissWord = viewModel.tutoring::dismissWord,
        onRepeatLine = viewModel::repeatLine,
        onStopRepeating = viewModel::stopRepeating,
        onChatGptTranslationChange = viewModel::setChatGptTranslation,
        onChatGptModelChange = viewModel::pickChatGptModel,
        onTranslateIntoChange = viewModel::setTranslateInto,
        onUntranslatedChange = viewModel::setUntranslated,
        onReadingScaleChange = viewModel::setReadingScale,
        onWordsScaleChange = viewModel::setWordsScale,
        onWordsCenteredChange = viewModel::setWordsCentered,
        onTranslationScaleChange = viewModel::setTranslationScale,
        onSignInWithChatGpt = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                signInNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                signInWithChatGpt()
            }
        },
        onCancelChatGptSignIn = viewModel::cancelChatGptSignIn,
        onSignOutOfChatGpt = viewModel::signOutOfChatGpt,
        onDismissChatGptWelcome = viewModel::dismissChatGptWelcome,
        onListenAlong = { withMicrophone(MicrophoneFor.LISTEN_ALONG) },
        onStopListeningAlong = viewModel::stopListeningAlong,
        // With Shizuku or root, in one tap, as in setup; otherwise, or once it couldn't, the steps.
        onAllowFollowing = { if (!viewModel.fixInOneTap(OneTapFix.FOLLOW)) viewModel.fixSteps(listOf(Need.Follow)) },
        onOpenAppInfo = { openAppInfo() },
        onThemeChange = ::selectTheme,
        onSearchResult = viewModel::searchResult,
        onNotFoundActionChange = viewModel::selectNotFoundAction,
        onTakeNotFoundOffer = viewModel::takeNotFoundOffer,
        onDismissNotFoundOffer = viewModel::dismissNotFoundOffer,
        onPaletteChange = { palette ->
            viewModel.selectPalette(palette)
            // The widgets wear the app's color too.
            lifecycleScope.launch { CrosstuneWidget.updateAllWidgets(applicationContext) }
        },
        onPureBlackChange = viewModel::setPureBlack,
        onReminderChange = { on -> if (on) remind() else viewModel.setReminder(false) },
        onReminderTimeChange = viewModel::setReminderTime,
        onReminderExact = ::allowExactReminders,
        onPlayingBarChange = viewModel::setPlayingBar,
        onLinesEarlyChange = viewModel::setLinesEarly,
        onFloat = ::float,
        onVisualsShadeChange = viewModel::setVisualsShade,
        onNextVisual = viewModel::nextVisual,
        onDropVisual = viewModel::dropVisual,
        onVisualOnChange = viewModel::setVisualOn,
        onSkipHeavyVisualsChange = viewModel::setSkipHeavyVisuals,
        onVisualsChangeEveryChange = viewModel::setVisualsChangeEvery,
        onVisualsChange = { on -> if (on) withMicrophone(MicrophoneFor.VISUALS) else viewModel.setVisuals(false) },
        onDismissLyrics = viewModel::dismissLyrics,
        onLyricsToPlayer = viewModel::lyricsToPlayer,
        onPickSong = viewModel::chooseSong,
        onDismissSongSearch = viewModel::dismissSongSearch,
        onTargetChange = viewModel::selectDefault,
        onResultTargetChange = viewModel::selectResultDestination,
        onMakeDefault = { viewModel.selectDefault(viewModel.uiState.resultDestination) },
        onInterceptChange = viewModel::setIntercepted,
        onFrontendRuleChange = viewModel::setFrontendRule,
        onRuleChange = viewModel::setRule,
        onAddCustom = viewModel::addCustomDestination,
        onRemoveCustom = viewModel::removeCustomDestination,
        onFrontendInstanceChange = viewModel::setFrontendInstance,
        onSetUpInOneTap = viewModel::setUpInOneTap,
        onAllowLinks = { if (!viewModel.fixInOneTap(OneTapFix.LINKS)) viewModel.fixSteps(listOf(Need.Links)) },
        onOpenFixes = viewModel::openFixes,
        onFixSteps = viewModel::fixSteps,
        onNextFix = viewModel::nextFix,
        onFixBack = viewModel::fixBack,
        onCloseFixes = viewModel::closeFixes,
        onOpenFix = ::openFix,
        onTryLink = ::tryLink,
        onOpenShizuku = { packageManager.getLaunchIntentForPackage(OneTapSetup.SHIZUKU_PACKAGE)?.let(::tryStartActivity) },
        onShowInCrosstuneFirstChange = viewModel::setShowInCrosstuneFirst,
        onPlayRightAwayChange = viewModel::setPlayRightAway,
        onKeepOffline = viewModel.offlineKeeping::keep,
        onOfflineSpaceChange = viewModel.offlineKeeping::setSpace,
        onOfflineLikesChange = viewModel.offlineKeeping::setLikes,
        onWakesForNextSongChange = viewModel::setWakesForNextSong,
        onOnlyMusicVideosChange = viewModel::setOnlyMusicVideos,
        onLanguageChange = { tag ->
            // Covering another app, recreating this stopped screen would run onStart and drop the cover; redraw the cover now and recreate once back.
            val covering = FloatingLyricsService.covering
            AppLanguage.set(this, tag, recreate = !covering)
            // The shortcuts and widgets speak it too. Not this screen's scope: the screen's made again in the new language.
            val shown = shortcutsOf(viewModel.uiState)
            viewModel.viewModelScope.launch {
                shown?.let { (recent, entries, app) -> shortcuts.update(recent, entries, app) }
                CrosstuneWidget.updateAllWidgets(applicationContext)
            }
            FloatingLyricsService.refreshCover(this)
        },
        onCopySearch = ::copySearch,
        onCopyLink = ::copyLink,
        onShareSearch = ::shareSearch,
        onHistoryEntryClick = viewModel::showHistoryEntry,
        onHistoryOpen = viewModel::openHistoryEntry,
        onRemoveHistory = viewModel::removeHistoryEntry,
        onOpenTrack = viewModel::openTrack,
        onPlayAll = { askToReturn { viewModel.playAll() } },
        onShuffleAll = { askToReturn { viewModel.playAll(shuffled = true) } },
        onCopySongs = { copyToClipboard("Crosstune songs", viewModel.songList(), R.string.songs_copied) },
        onShareSongs = { viewModel.songList()?.let { startActivity(shareChooser(it)) } },
        onClearHistory = viewModel::clearHistory,
        onUndoClearHistory = viewModel::undoClearHistory,
        onForgetClearedHistory = viewModel::forgetClearedHistory,
        onCancelHandoff = viewModel::cancelHandoff,
        onOpenAppLinkSettings = { openLinkSettingsOf(it.packageName) },
        onDismissNotices = viewModel::dismissNotices,
        onUpdate = viewModel::openUpdate,
        onOpenPlayingNow = viewModel::openPlayingNow,
        onPeekPlayingNow = viewModel::peekPlayingNow,
        onPlayingNowPlayPause = viewModel::playingNowPlayPause,
        onPlayingNowSkip = viewModel::playingNowSkip,
        onOpenPlayingUnnamed = viewModel::openPlayingUnnamed,
        onPeekPlayingUnnamed = viewModel::peekPlayingUnnamed,
        onPlayingBarInSight = viewModel::playingBarInSight,
        onSettingsLeft = viewModel::settingsLeft,
        loadArtwork = viewModel.artwork::load,
        covers = viewModel.artwork
    )

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    /**
     * What the launcher's and share sheet's shortcuts show for [state]: the latest songs, whether the share
     * sheet's are on, and its app. Null till Android has said what apps there are, so they don't drop out for
     * a moment and come back. Converted links saved on an entry don't change its shortcut, so they're left out.
     */
    private fun shortcutsOf(state: UiState): Triple<List<HistoryEntry>, Boolean, MusicService?>? {
        if (!state.systemStateKnown) return null
        val recent = state.history.take(AppShortcuts.MAX_RECENT).map { it.copy(destinationLinks = emptyMap()) }
        return Triple(recent, state.shareSheetEntries, state.shareSheetApp)
    }

    override fun onResume() {
        super.onResume()
        refresh()
        recognizers = SongRecognizers.available(this)
        viewModel.refreshReminder()
        // Allowed in Android's settings, as just asked to, reminders are on now.
        if (remindOnceAllowed && viewModel.uiState.reminder.allowed) remindersOn()
        remindOnceAllowed = false
        // Its steps left without allowing it, the words don't float later out of the blue.
        if (viewModel.uiState.fixes?.need != Need.Float) floatOnceAllowed = false
        // Let show over other apps, as just asked to, the words float now.
        if (floatOnceAllowed && viewModel.uiState.canFloatOverApps) {
            floatOnceAllowed = false
            float()
        }
    }

    /**
     * What may have changed outside Crosstune: links just allowed, a music app installed, following
     * music apps allowed, the microphone, or showing over other apps.
     */
    private fun refresh() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            appPreferences().edit().remove(KEY_MICROPHONE_DENIED).apply()
        }
        viewModel.refreshSystemState()
        viewModel.refreshFollowing()
        viewModel.setCanFloatOverApps(Settings.canDrawOverlays(this))
    }

    /** Opens Android's page where [need] is done, with the guide floating over it. */
    private fun openFix(need: Need) {
        // Opened, before Android 12 it's no longer known whether they're allowed, until a test link says.
        if (need == Need.Links) viewModel.dismissLinkSettingsHelper()
        if (need == Need.Float) floatOnceAllowed = true
        val open = pageFor(need)
        // Without picture-in-picture, or where the guide would cover what it asks for, the steps wait here in Crosstune.
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) || !viewModel.uiState.guideFloats(need)) return open()
        GuideActivity.host = guideHost
        guideOpens = open
        startActivity(Intent(this, GuideActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Android's page for [need]. Alarms and reminders are the user's to allow, so that page is asked for by name. */
    private fun pageFor(need: Need): Context.() -> Unit = when (need) {
        is Need.StopApp -> fun Context.() = openLinkSettingsOf(need.app.packageName)
        Need.Links -> fun Context.() = openLinkSettingsOf(packageName)
        Need.Microphone -> Context::openAppInfo
        Need.Follow -> (viewModel.uiState.phone == Phone.TV).let { tv -> fun Context.() = openNotificationAccess(tv) }
        Need.Float -> Context::openOverlaySettings
        Need.Exact -> fun Context.() { tryStartActivity(PracticeReminders(this).exactPage) }
    }

    /** What Android's page the guide floats over is, opened from it or, without one, from here. */
    private var guideOpens: Context.() -> Unit = {}

    private val guideHost = object : GuideHost {
        override val state get() = viewModel.uiState
        override val dark get() = floatingHost.dark
        override fun refresh() = this@MainActivity.refresh()
        override fun open(guide: Context?) = (guide ?: this@MainActivity).guideOpens()
        override fun back(guide: Context) {
            guide.startActivity(Intent(guide, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }

    /** Before Android 12, a link of the service [need] is about, which reaches Crosstune once its links do. */
    private fun tryLink(need: Need) {
        viewModel.uiState.testService(need)?.let { tryStartActivity(Intent(Intent.ACTION_VIEW, testLink(it).toUri()).addCategory(Intent.CATEGORY_BROWSABLE)) }
    }

    /**
     * The words float over other apps now, Crosstune going behind, once Android allows it: with
     * Shizuku or root, in one tap; otherwise the steps show how. On Android 13 their notification,
     * which unlocks them, is asked about once first.
     */
    private fun float() {
        if (!Settings.canDrawOverlays(this)) {
            if (!viewModel.fixInOneTap(OneTapFix.FLOAT) { float() }) viewModel.fixSteps(listOf(Need.Float))
            return
        }
        val prefs = appPreferences()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !prefs.getBoolean(KEY_ASKED_NOTIFICATIONS, false) &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            prefs.edit().putBoolean(KEY_ASKED_NOTIFICATIONS, true).apply()
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        floatNow()
    }

    /**
     * Turns reminders on, once Android lets them show: asked here where it still asks, or else in its
     * settings, and on once back if they were allowed there.
     */
    private fun remind() {
        val denied = appPreferences().getBoolean(KEY_REMINDER_DENIED, false)
        val asks = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !denied && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        when {
            viewModel.uiState.reminder.allowed -> remindersOn()
            asks -> reminderPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else -> {
                remindOnceAllowed = true
                tryStartActivity(remindersFactory(applicationContext).settingsPage)
            }
        }
    }

    /**
     * Turns reminders on, and, once, takes the user to Android's page where exact alarms are allowed
     * if they aren't yet and Shizuku or root cannot allow them. Without it a reminder can come late. Asked after
     * notifications, since the time is no use for one that can't show. Turned off and on again, or
     * said no to, it isn't asked again; settings says it and goes there.
     */
    private fun remindersOn() {
        viewModel.setReminder(true)
        if (viewModel.uiState.reminder.exact) return
        // With Shizuku or root it's allowed in one tap, the tap that turned them on, so it's never asked.
        if (viewModel.fixInOneTap(OneTapFix.EXACT)) return
        val prefs = appPreferences()
        if (!prefs.getBoolean(KEY_ASKED_EXACT_ALARMS, false)) {
            prefs.edit().putBoolean(KEY_ASKED_EXACT_ALARMS, true).apply()
            openExactAlarmPage()
        }
    }

    /** Alarms and reminders allowed, from settings: in one tap with Shizuku or root, otherwise on Android's page. */
    private fun allowExactReminders() {
        if (!viewModel.fixInOneTap(OneTapFix.EXACT)) openExactAlarmPage()
    }

    private fun openExactAlarmPage() {
        tryStartActivity(remindersFactory(applicationContext).exactPage)
    }

    /** Signs in with ChatGPT, kept running while the browser signs in, until it's done, however it ends. */
    private fun signInWithChatGpt() {
        ChatGptSignInService.start(this)
        viewModel.signInWithChatGpt(done = { ChatGptSignInService.stop(applicationContext) })
    }

    private fun floatNow() {
        if (viewModel.uiState.lyricsFor == null) return
        floatedWhenBack = false
        coverUp = false
        floatingOverApps = true
        viewModel.floatWords(true)
        viewModel.uncover()
        FloatingLyricsService.start(this, floatingHost)
        moveTaskToBack(true)
    }

    /** The whole screen covers the app a song plays in, which goes on playing under it. */
    private fun cover() {
        // Floating the words already, the service keeps them rather than cover the app: it says whether it covers.
        coverUp = true
        floatingOverApps = true
        FloatingLyricsService.start(this, floatingHost, whole = true)
    }

    /**
     * The app covered comes out from under the cover, as one that plays nothing does, to say why. A cover not up yet
     * doesn't come up, and words the service floated on rather than cover the app stay.
     */
    private fun letGo() {
        if (!FloatingLyricsService.covering) {
            coverUp = false
            return viewModel.uncover()
        }
        FloatingLyricsService.stop(this)
        floatingHost.closed()
    }

    /** Opened from the screen covering another app, an app would show under it, so it goes first. */
    override fun startActivity(intent: Intent, options: Bundle?) {
        if (viewModel.uiState.coveringApp) letGo()
        super.startActivity(intent, options)
    }

    /** Back in sight, the words stop floating, and listening along with them, and on to the next song, picks up again. */
    override fun onStart() {
        super.onStart()
        dismissReturnToCard()
        // Back from Android's settings, the guide floating over them is done with.
        GuideActivity.close()
        // Even from a screen made again since, in a new look or language; but a new screen only handing a
        // link on, over another app, leaves them floating from the screen before.
        val floating = FloatingLyricsService.host
        if (floating != null && !(viewModel.uiState.handingOff && floating !== floatingHost)) {
            floatedWhenBack = true
            FloatingLyricsService.stop(this)
        }
        coverUp = false
        floatingOverApps = false
        viewModel.floatWords(false)
        viewModel.uncover()
        viewModel.resumeListeningAlong()
        viewModel.resumeFollowingNext()
        if (listenAlongWhenBack) {
            listenAlongWhenBack = false
            withMicrophone(MicrophoneFor.LISTEN_ALONG)
        }
        if (AppLanguage.needsRecreate(this, language)) recreate()
    }

    /**
     * Listening stops once Crosstune is out of sight, which it may no longer do, and the words stay on
     * the song they show; a rotation keeps both, and so do words floating in their own window.
     */
    override fun onStop() {
        super.onStop()
        floatedWhenBack = false
        if (isChangingConfigurations) return
        // Left with the words open, they're kept, as Android may close the app before they're shut.
        viewModel.keep()
        if (viewModel.uiState.listening) viewModel.stopListening()
        viewModel.pausePracticeSound()
        if (!floatingOverApps) {
            viewModel.pauseListeningAlong()
            viewModel.pauseFollowingNext()
        }
    }

    /** Closed for good, nothing's left for the words to float out of. */
    override fun onDestroy() {
        chordWikiHost.detach(this)
        super.onDestroy()
        if (!isChangingConfigurations && FloatingLyricsService.host === floatingHost) FloatingLyricsService.stop(this)
        // The guide's host is this screen, which mustn't outlive it.
        if (isFinishing && GuideActivity.host === guideHost) GuideActivity.host = null
    }

    private fun listen() = withMicrophone(MicrophoneFor.LISTEN)

    /**
     * Listens as [purpose] says, asking for the microphone first if it hasn't been allowed; turned
     * down for good, Android won't ask, so the steps show how to allow it in settings.
     */
    private fun withMicrophone(purpose: MicrophoneFor) {
        afterMicrophone = purpose
        when (microphoneAccess(this)) {
            MicAccess.ALLOWED -> listenFor(purpose)
            MicAccess.ASKABLE -> microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
            MicAccess.DENIED -> viewModel.fixSteps(listOf(Need.Microphone))
        }
    }

    private fun listenFor(purpose: MicrophoneFor) = when (purpose) {
        MicrophoneFor.LISTEN -> viewModel.listen()
        MicrophoneFor.LISTEN_FOR_LYRICS -> viewModel.listen(lyrics = true)
        MicrophoneFor.LISTEN_ALONG -> viewModel.listenAlong()
        MicrophoneFor.VISUALS -> viewModel.setVisuals(true)
        MicrophoneFor.ALLOW -> Unit
    }

    /**
     * Lyrics listen along with the song, so the first time they open, the microphone is asked for,
     * unless it's allowed already; only then, so a screen made again with them open doesn't ask over
     * a question Android is still asking.
     */
    private fun askMicrophoneOnce() {
        val prefs = appPreferences()
        if (prefs.getBoolean(KEY_ASKED_MICROPHONE, false)) return
        prefs.edit().putBoolean(KEY_ASKED_MICROPHONE, true).apply()
        if (microphoneAccess(this) == MicAccess.ASKABLE) withMicrophone(MicrophoneFor.ALLOW)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_PENDING_CLIPBOARD_READ, pendingClipboardRead)
        outState.putString(STATE_MICROPHONE_FOR, afterMicrophone.name)
        val state = viewModel.uiState
        if (state.handlingIncomingLink) outState.putString(STATE_INCOMING_LINK, state.linkText)
    }

    /**
     * Reopening from Recents replays the original link; the app is shown instead of opening it again. And a
     * phone's cast that opened Crosstune brings its song through Google Cast, not in the intent.
     */
    private fun isNotALink(intent: Intent) =
        intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0 || castReceiver(applicationContext).handle(intent)

    private fun handleIntent(intent: Intent) {
        if (isNotALink(intent)) return

        when (intent.action) {
            // The widget's songs ask to be shown here rather than opened. Back from signing in with
            // ChatGPT, it's all done by then.
            Intent.ACTION_VIEW -> handleLink(intent)
            ACTION_OPEN_RECENT -> viewModel.openRecent(intent.dataString)
            ACTION_PRACTISE -> if (intent.component?.className == PRACTISE_ALIAS) viewModel.practiseDue()
            Intent.ACTION_SEND -> {
                // Some apps share styled text, which getStringExtra would drop.
                val shared = listOf(Intent.EXTRA_TEXT, Intent.EXTRA_SUBJECT)
                    .mapNotNull { intent.getCharSequenceExtra(it)?.toString() }
                resolveShared(shared.firstOrNull { it.isNotBlank() } ?: shared.firstOrNull() ?: return, fromClipboard = false)
            }
            Intent.ACTION_PROCESS_TEXT -> viewModel.resolveIncoming(intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString())
            ACTION_PASTE_FROM_CLIPBOARD -> pendingClipboardRead = intent.component?.className == PASTE_ALIAS
            ACTION_LISTEN -> if (intent.component?.className == LISTEN_ALIAS) {
                withMicrophone(if (intent.getBooleanExtra(EXTRA_LYRICS, false)) MicrophoneFor.LISTEN_FOR_LYRICS else MicrophoneFor.LISTEN)
            }
        }
    }

    /** A link opened here: a test link Crosstune sent itself says its links reach it, and is nothing to look up. */
    private fun handleLink(intent: Intent) {
        if (intent.data?.fragment == TEST_LINK) return viewModel.linkTested(intent.data?.host)
        if (intent.data?.scheme != ChatGpt.RETURN_SCHEME) viewModel.resolveIncoming(
            intent.dataString,
            show = intent.getBooleanExtra(EXTRA_SHOW_SONG, false),
            keepWords = floatedWhenBack
        )
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        if (!pendingClipboardRead) return pasteFreshCopy()
        pendingClipboardRead = false
        resolveShared(clipboardText(), fromClipboard = true)
    }

    /**
     * A music link copied a moment ago, e.g. in another app just left, is looked up as if pasted, once.
     * Android says when a clip was copied, and from Android 12 whether it's a link, without reading
     * it, so other text isn't read, and Android's "pasted" note only shows for a link.
     */
    private fun pasteFreshCopy() {
        if (!viewModel.readyForCopy) return
        val description = getSystemService(ClipboardManager::class.java)?.primaryClipDescription ?: return
        val prefs = appPreferences()
        val copiedAt = description.timestamp
        if (!isFreshCopy(copiedAt, prefs.getLong(KEY_CLIP_SEEN, 0L), System.currentTimeMillis())) return
        prefs.edit().putLong(KEY_CLIP_SEEN, copiedAt).apply()
        if (!description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && description.classificationStatus == ClipDescription.CLASSIFICATION_COMPLETE &&
            description.getConfidenceScore(TextClassifier.TYPE_URL) == 0f
        ) return
        val text = clipboardText() ?: return
        if (MusicLinks.parse(text) != null) viewModel.pasteCopy(text)
    }

    /**
     * A link shared to Crosstune, or copied and opened from a launcher shortcut. A share sheet
     * entry may have picked an app to open it in, or to share or show it instead; either beats
     * showing it first. Each use is reported, so Android puts the entries used most up front.
     */
    private fun resolveShared(text: String?, fromClipboard: Boolean) {
        val chosen = AppShortcuts.chosenDestination(intent)
        val action = AppShortcuts.chosenAction(intent)
        intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID)?.let { getSystemService(ShortcutManager::class.java)?.reportShortcutUsed(it) }
        val show = action == AppShortcuts.ShareAction.SHOW
        val after = if (action == AppShortcuts.ShareAction.SHARE) AfterLookup.SHARE else AfterLookup.OPEN
        if (fromClipboard) viewModel.resolveClipboard(text, chosen, show, after) else viewModel.resolveIncoming(text, chosen, show, after, keepWords = floatedWhenBack)
    }

    /** Android only lets the focused app read the clipboard, which it is here: after focus or a tap. */
    private fun clipboardText(): String? {
        val clip = getSystemService(ClipboardManager::class.java)?.primaryClip
        return clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
    }

    /** Light, dark or as the phone is: from Android 12 Android itself is told, so the launch screen matches too. */
    private fun selectTheme(theme: ThemeMode) {
        viewModel.selectTheme(theme)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val mode = when (theme) {
                ThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
                ThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
                ThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
            }
            getSystemService(UiModeManager::class.java).setApplicationNightMode(mode)
        }
    }

    private fun open(effect: Effect.Open) {
        if (effect.qobuz?.superseded == true) return
        val uri = effect.url.toUri()
        val floatOn = floatsOnAfter(effect.finishAfterOpen)
        // In Crosstune's task, an old link can bring back the app's last screen instead of opening the song.
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK
        // A service's own app stands in for the builds patched from it and its TV app, whichever is installed; a build chosen by name is only itself.
        val apps = effect.packageName?.let { MusicService.appLinksIn(it, effect.url) }.orEmpty()
        // An app that opens no page of its website's is asked for the song by search instead.
        val search = effect.packageName?.let { MusicService.searchIn(it, effect.url, effect.asking) }
        val inApp = search?.let { tryStartActivityTwice(it.addFlags(flags)) } == true || apps.any { (app, link) ->
            // Closing as it opens it gives Crosstune the time to open it again; a screen that stays doesn't.
            if (!effect.finishAfterOpen && MusicService.ofOwnApp(app) == MusicService.QOBUZ) openLeavingTimeToOpenAgain(Intent(Intent.ACTION_VIEW, link.toUri()).setPackage(app))
            else tryStartMusicActivity(Intent(Intent.ACTION_VIEW, link.toUri()).setPackage(app).addFlags(flags))
        }
        val opened = inApp || openOutsideCrosstune(uri, flags)
        effect.qobuz?.started(opened)
        // Only a song opened in its app has an app load another song; a browser, a sign-in page or an update has none.
        if (inApp) viewModel.songOpenedInApp()
        when {
            !opened -> viewModel.showError(AppError.NO_APP_TO_OPEN)
            floatOn -> floatOn()
            effect.finishAfterOpen -> finish()
        }
    }

    private fun show(effect: Effect.Show) {
        val launch = packageManager.getLaunchIntentForPackage(effect.packageName)
        val floatOn = floatsOnAfter(effect.finishAfterOpen)
        when {
            launch == null || !tryStartActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) -> if (effect.saysWhenItFails) viewModel.showError(AppError.NO_APP_TO_OPEN)
            floatOn -> floatOn()
            effect.finishAfterOpen -> finish()
        }
    }

    /** Done handing on a link, the words float again, over the app it went to, rather than Crosstune closing. */
    private fun floatOn() {
        viewModel.handedOn()
        floatNow()
    }

    /** Whether, done with what it only came back to hand on, the words float again rather than Crosstune closing. */
    private fun floatsOnAfter(finishAfterOpen: Boolean) = finishAfterOpen && floatedWhenBack && viewModel.uiState.lyricsFor != null

    /** Touched, this screen is in use: what it does next no longer floats the words again. */
    override fun onUserInteraction() {
        super.onUserInteraction()
        floatedWhenBack = false
    }

    /**
     * Opens [uri] in any app but Crosstune. Crosstune may be the default handler for music links,
     * so a plain VIEW intent could loop straight back here.
     */
    private fun openOutsideCrosstune(uri: Uri, flags: Int): Boolean {
        // Custom destinations may use an app's own scheme, which Crosstune never handles.
        if (uri.scheme != "https" && uri.scheme != "http") return tryStartActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(flags))
        val intent = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(flags)
        val others = packageManager.queryIntentActivities(intent, 0).filter { it.activityInfo.packageName != packageName }
        if (others.isEmpty()) return false
        val defaultPackage = packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
        // Each app is named outright: resolving the link itself, Android keeps to the apps allowed
        // its site, Crosstune among them, and leaves browsers out, so a chooser could come up empty.
        val targets = others.map { Intent(intent).setClassName(it.activityInfo.packageName, it.activityInfo.name) }
        return when {
            defaultPackage != null && others.any { it.activityInfo.packageName == defaultPackage } -> tryStartActivity(intent.setPackage(defaultPackage))
            targets.size == 1 -> tryStartActivity(targets[0])
            else -> tryStartActivity(
                Intent.createChooser(targets[0], null).putExtra(Intent.EXTRA_INITIAL_INTENTS, targets.drop(1).toTypedArray())
            )
        }
    }

    private fun copySearch() {
        copyToClipboard("Crosstune search query", viewModel.searchQuery(), R.string.search_copied_to_clipboard)
    }

    private fun copyLink() {
        copyToClipboard("Crosstune link", viewModel.destinationUrl(), R.string.link_copied_to_clipboard)
    }

    private fun copyToClipboard(label: String, text: String?, confirmationRes: Int) {
        text ?: return
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        // Copied here, it's not pasted back on coming back.
        appPreferences().edit().putLong(KEY_CLIP_SEEN, System.currentTimeMillis()).apply()
        // Android 13+ shows its own confirmation whenever the clipboard changes.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(this, AppLanguage.words(applicationContext).getString(confirmationRes), Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareSearch() {
        val url = viewModel.destinationUrl() ?: return
        startActivity(shareChooser(url))
    }

    /**
     * The share sheet for [url]. Crosstune itself is left out, its share sheet entries included:
     * sharing to it from here would only loop.
     */
    private fun shareChooser(url: String): Intent {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
        }
        return Intent.createChooser(shareIntent, AppLanguage.words(applicationContext).getString(R.string.share_search_link))
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this, MainActivity::class.java)))
    }
}

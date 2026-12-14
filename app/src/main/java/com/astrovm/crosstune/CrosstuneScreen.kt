package com.astrovm.crosstune

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.alpha
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.ExperimentalTransitionApi
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.runtime.key
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.customActions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.annotation.DrawableRes
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FabPosition
import androidx.compose.material3.Icon
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import kotlinx.coroutines.launch
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import com.astrovm.crosstune.ui.theme.Palette

internal const val RESULT_TAG = "result"
internal const val PRACTICE_BADGE_TAG = "practice-badge"
internal const val RESULT_TEXT_TAG = "result-text"
internal const val DEFAULT_MENU_TAG = "default_destination"
internal const val MENU_VALUE_TAG = "menu-value"
internal const val NOW_PLAYING_TAG = "now_playing"

/** What the main screen keeps of where the remote goes back to there, for a player that closes to hand it to the bar. */
internal val LocalMainFocus = staticCompositionLocalOf<ScreenFocus?> { null }

/** How tall the card's main button is, at least: more than a touch target, as it's the point of the card. */
private val ICON_BUTTON = 56.dp

/** Where the remote comes back to the card's first other way in, after the main button's. */
private const val OPEN_FOCUS = "open"

/** Where the remote comes back to the card's second other way in, which opens the song without playing it. */
private const val ARROW_FOCUS = "arrow"

/** Where the remote comes back to ⋮, the tools a song needs less often. */
private const val MORE_FOCUS = "more"

/** The song Back just put away on a TV, by its link, whose Recent row takes the remote; [focused] once it has. */
private class ClosedSong(val url: String, val focused: () -> Unit)

private val LocalClosedSong = compositionLocalOf<ClosedSong?> { null }

/** The flat tools under a result's main button: lyrics, copy, share, keep offline. */
internal const val CARD_TOOLS_TAG = "card_tools"

internal data class ScreenActions(
    val onUrlChange: (String) -> Unit = {},
    val onResolve: () -> Unit = {},
    val onPaste: () -> Unit = {},
    /** What names a song playing nearby: Crosstune itself first, then Shazam and Google. */
    val recognizers: List<SongRecognizer> = emptyList(),
    /** The one the Recognize button opens: Crosstune, listening itself. */
    val recognizer: SongRecognizer? = null,
    val onRecognize: (SongRecognizer) -> Unit = {},
    /** Names what's playing and opens its words straight away, as the lyrics tile does. */
    val onLyricsNow: () -> Unit = {},
    val onStopListening: () -> Unit = {},
    /** Android's settings for Crosstune, where the microphone is allowed. */
    val onOpenMicrophoneSettings: () -> Unit = {},
    val onClear: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onOpen: () -> Unit = {},
    val onPlayResult: () -> Unit = {},
    val onClosePlayer: () -> Unit = {},
    val onPlayerOpenApp: () -> Unit = {},
    val onPlayerOpenWith: () -> Unit = {},
    val onPlayerMenu: () -> Unit = {},
    val onPlayerPlayPause: () -> Unit = {},
    val onPlayerSkip: (next: Boolean) -> Unit = {},
    val onPlayerShuffle: () -> Unit = {},
    val onPlayerRepeat: () -> Unit = {},
    val onPlayerLike: () -> Unit = {},
    /** Plays one of the songs up next now, by the app's number for it. */
    val onPlayerPlayQueued: (Long, Int) -> Unit = { _, _ -> },
    /** Plays the list on from the song up next at this place, one Crosstune still has to ask for. */
    val onPlayerPlayLater: (Int) -> Unit = {},
    /** Moves the song up next at one place to another. */
    val onPlayerMoveQueued: (from: Int, to: Int) -> Unit = { _, _ -> },
    val onPlayerCard: () -> Unit = {},
    /** Pauses the music in so many minutes, or once the song ends, without them. */
    val onPlayerSleep: (minutes: Int?) -> Unit = {},
    val onPlayerSleepOff: () -> Unit = {},
    val onPlayerSeek: (Long) -> Unit = {},
    val onPlayerLyrics: () -> Unit = {},
    val onOpenWith: (Destination) -> Unit = {},
    val onOpenOriginal: () -> Unit = {},
    val onDismissPicker: () -> Unit = {},
    val onTargetChange: (Destination) -> Unit = {},
    val onResultTargetChange: (Destination) -> Unit = {},
    val onMakeDefault: () -> Unit = {},
    val onInterceptChange: (MusicService, Boolean) -> Unit = { _, _ -> },
    val onFrontendRuleChange: (Frontend, Destination?) -> Unit = { _, _ -> },
    val onRuleChange: (MusicService, Destination?) -> Unit = { _, _ -> },
    val onAddCustom: (String, String) -> Boolean = { _, _ -> false },
    val onRemoveCustom: (Destination.Custom) -> Unit = {},
    val onFrontendInstanceChange: (Frontend, String) -> Boolean = { _, _ -> false },
    /** Fixes all there is at once, through Shizuku or root. */
    val onSetUpInOneTap: () -> Unit = {},
    /** Allows Crosstune's links: in one tap with Shizuku or root, otherwise the steps show how. */
    val onAllowLinks: () -> Unit = {},
    /** The list of things to fix, from its bar. */
    val onOpenFixes: () -> Unit = {},
    /** The steps of these, one at a time. */
    val onFixSteps: (List<Need>) -> Unit = {},
    /** On to the next thing to fix, done or skipped. */
    val onNextFix: () -> Unit = {},
    /** Out of the steps, back to where they were opened. */
    val onFixBack: () -> Unit = {},
    val onCloseFixes: () -> Unit = {},
    /** Opens Android's page where this is done, with the guide floating over it, or asks for the microphone. */
    val onOpenFix: (Need) -> Unit = {},
    /** Before Android 12, a link that shows whether links reach Crosstune. */
    val onTryLink: (Need) -> Unit = {},
    val onOpenShizuku: () -> Unit = {},
    /** Where tapped and shared links go: an app, or null for Crosstune. */
    val onShowInCrosstuneFirstChange: (Boolean) -> Unit = {},
    val onPlayRightAwayChange: (Boolean) -> Unit = {},
    val onKeepOffline: () -> Unit = {},
    val onOfflineSpaceChange: (Int) -> Unit = {},
    val onOfflineLikesChange: (Boolean) -> Unit = {},
    val onWakesForNextSongChange: (Boolean) -> Unit = {},
    val onOnlyMusicVideosChange: (Boolean) -> Unit = {},
    val onLanguageChange: (String?) -> Unit = {},
    val onCopySearch: () -> Unit = {},
    val onCopyLink: () -> Unit = {},
    val onShareSearch: () -> Unit = {},
    val onHistoryEntryClick: (HistoryEntry) -> Unit = {},
    val onHistoryOpen: (HistoryEntry) -> Unit = {},
    val onRemoveHistory: (HistoryEntry) -> Unit = {},
    val onOpenTrack: (MusicMetadata) -> Unit = {},
    val onCopySongs: () -> Unit = {},
    /** Plays the songs through, as one queue at a time of as many as YouTube takes. */
    val onPlayAll: () -> Unit = {},
    val onShuffleAll: () -> Unit = {},
    val onShareSongs: () -> Unit = {},
    val onClearHistory: () -> Unit = {},
    val onUndoClearHistory: () -> Unit = {},
    val onForgetClearedHistory: () -> Unit = {},
    val onCancelHandoff: () -> Unit = {},
    val onOpenAppLinkSettings: (LinkApp) -> Unit = {},
    /** Closes the notice about an update, by its version. */
    val onDismissNotices: (Set<String>) -> Unit = {},
    val onUpdate: () -> Unit = {},
    /** Opens the player on the song a music app plays now. */
    val onOpenPlayingNow: () -> Unit = {},
    val onPeekPlayingNow: () -> Unit = {},
    val onPlayingNowPlayPause: () -> Unit = {},
    val onPlayingNowSkip: () -> Unit = {},
    /** Shows the song heard in what an app plays with no song named. */
    val onOpenPlayingUnnamed: () -> Unit = {},
    val onPeekPlayingUnnamed: () -> Unit = {},
    /** Says whether the bar with what an app plays with no song named is on screen, the only time it's named by ear. */
    val onPlayingBarInSight: (Boolean) -> Unit = {},
    val onSettingsLeft: () -> Unit = {},
    /** Fetches the shown song's words and shows them. */
    val onShowLyrics: () -> Unit = {},
    /** Closes the words. */
    val onDismissLyrics: () -> Unit = {},
    val onLyricsToPlayer: () -> Unit = {},
    /** Keeps the microphone listening along with the words shown, to stay in time with them. */
    val onListenAlong: () -> Unit = {},
    val onStopListeningAlong: () -> Unit = {},
    /** Moves the music app playing the song to where a line of its words is sung. */
    val onSeekLyrics: (Long) -> Unit = {},
    /** Plays or pauses the song in the music app the words follow. */
    val onPlayPause: () -> Unit = {},
    /** Has the music app go on to its next song (true), or back to the one before. */
    val onSkipSong: (next: Boolean) -> Unit = {},
    /** The line of the timed words being sung right now, as the user taps it, to put the words in time. */
    val onSyncLine: (Int) -> Unit = {},
    /** All the words moved by this many milliseconds in the song, later when it's positive. */
    val onNudgeSync: (Long) -> Unit = {},
    /** The words back in time as they were found. */
    val onResetSync: () -> Unit = {},
    /** A report on the words sent, from this version of the app, with what the user says is wrong. */
    val onSendReport: (comment: String) -> Unit = {},
    /** The report written, sent or not. */
    val onCloseReport: () -> Unit = {},
    /** The reading shown for a word, in a line, marked wrong, with the right one when the user says it. */
    val onReportReading: (word: Word, index: Int, right: String) -> Unit = { _, _, _ -> },
    /** Problems Crosstune finds with songs reported by itself from now on, or not. */
    val onAllowAutoReports: (Boolean) -> Unit = {},
    /** The offer to do so closed for now, not as a no. */
    val onCloseAutoReportOffer: () -> Unit = {},
    val onFetchSingingModel: () -> Unit = {},
    val onCloseSingingModel: () -> Unit = {},
    val onReadingsChange: (Boolean) -> Unit = {},
    val onRomanizedChange: (Boolean) -> Unit = {},
    val onRomajiTypedChange: (Boolean) -> Unit = {},
    val onKatakanaAsHiraganaChange: (Boolean) -> Unit = {},
    val onCardTypesChange: (List<CardType>, Boolean) -> Unit = { _, _ -> },
    val onTranslationChange: (Boolean) -> Unit = {},
    val onRetryTranslation: () -> Unit = {},
    val onRetryChords: () -> Unit = {},
    val onChordsChange: (Boolean) -> Unit = {},
    val onToggleSavedLine: (Int) -> Unit = {},
    val onUseLineTime: (SavedLine, Int, LyricLine) -> Unit = { _, _, _ -> },
    /** Looks up a word, in the line it's in, by the line's index. */
    val onLookUpWord: (Word, Int) -> Unit = { _, _ -> },
    val onExplainLine: (Int) -> Unit = {},
    val onStartPractice: () -> Unit = {},
    /** Practises only the lines of the song whose words show. */
    val onPractiseSong: () -> Unit = {},
    /** Practises only the lines of the song given, from the list of songs to practise. */
    val onPractiseSongOf: (MusicMetadata) -> Unit = {},
    /** The card's line read as given, one reading for each of its kanji, put right by hand. */
    val onReadCardAs: (List<String>) -> Unit = {},
    val onTurnPractice: () -> Unit = {},
    val onGradePractice: (Grade) -> Unit = {},
    val onStopPractice: () -> Unit = {},
    val onReplayLine: () -> Unit = {},
    /** The small YouTube player's picture, for the card its line plays in. */
    val linePlayerView: () -> android.view.View? = { null },
    val onBackToBefore: () -> Unit = {},
    /** Keeps the lines of the words shown given by index, lets the kept ones given go, and practises the song when asked. */
    val onChooseLines: (List<Int>, List<SavedLine>, Boolean) -> Unit = { _, _, _ -> },
    /** Lines let go kept again, as they were, as when a song's removal is undone. */
    val onKeepAgain: (List<SavedLine>) -> Unit = {},
    /** Asks ChatGPT a question about a line, by its index. */
    val onAskAboutLine: (Int, String) -> Unit = { _, _ -> },
    /** Has ChatGPT explain what the whole song is about. */
    val onExplainSong: () -> Unit = {},
    /** Asks ChatGPT a question about the whole song. */
    val onAskAboutSong: (String) -> Unit = {},
    /** The words as written, or only in kana or Latin letters. */
    val onWordsAsChange: (WordsAs) -> Unit = {},
    val onFindWordsToKnow: () -> Unit = {},
    /** Saves one of the song's words to know, or lets it go. */
    val onToggleSavedWord: (KeyWord) -> Unit = {},
    val onAboutArtist: () -> Unit = {},
    /** Lists songs like this one, as ChatGPT finds them. */
    val onSongsLike: (MusicMetadata) -> Unit = {},
    /** Has ChatGPT write sentences using a line's words, by the line's index. */
    val onFindExamples: (Int) -> Unit = {},
    /** Opens a song ChatGPT named, by its title and artist. */
    val onOpenNamedSong: (String, String) -> Unit = { _, _ -> },
    /** Lists the songs ChatGPT found for a description as a playlist. */
    val onPlaylistFromSearch: () -> Unit = {},
    val onDismissWord: () -> Unit = {},
    val onRepeatLine: (Int) -> Unit = {},
    val onStopRepeating: () -> Unit = {},
    /** ChatGPT translates, signed in, or else Google Translate. */
    val onChatGptTranslationChange: (Boolean) -> Unit = {},
    /** Asks ChatGPT this model, by its slug, from now on. */
    val onChatGptModelChange: (String) -> Unit = {},
    /** One of the app's languages to translate into, or null for the app's own. */
    val onTranslateIntoChange: (String?) -> Unit = {},
    /** The languages, by code, whose songs aren't translated. */
    val onUntranslatedChange: (Set<String>) -> Unit = {},
    /** How big readings are beside the words; kept when [save]d, once let go. */
    val onReadingScaleChange: (scale: Float, save: Boolean) -> Unit = { _, _ -> },
    val onWordsScaleChange: (scale: Float, save: Boolean) -> Unit = { _, _ -> },
    /** Centers the words on the lyrics screen, or sets them at the start of the line. */
    val onWordsCenteredChange: (Boolean) -> Unit = {},
    val onTranslationScaleChange: (scale: Float, save: Boolean) -> Unit = { _, _ -> },
    val onSignInWithChatGpt: () -> Unit = {},
    val onCancelChatGptSignIn: () -> Unit = {},
    val onSignOutOfChatGpt: () -> Unit = {},
    val onDismissChatGptWelcome: () -> Unit = {},
    /** Lets the words follow music apps: in one tap with Shizuku or root, otherwise the steps show how. */
    val onAllowFollowing: () -> Unit = {},
    /** Opens Crosstune's App info, where restricted settings are allowed. */
    val onOpenAppInfo: () -> Unit = {},
    val onThemeChange: (ThemeMode) -> Unit = {},
    /** Searches for the result by its name where it goes, whether or not it was found there. */
    val onSearchResult: () -> Unit = {},
    val onNotFoundActionChange: (NotFoundAction) -> Unit = {},
    /** Takes the not-found offer's way: where the song is, or a search where it was going. */
    val onTakeNotFoundOffer: (original: Boolean, remember: Boolean) -> Unit = { _, _ -> },
    val onDismissNotFoundOffer: () -> Unit = {},
    val onPaletteChange: (Palette) -> Unit = {},
    val onPureBlackChange: (Boolean) -> Unit = {},
    /** Due cards asked back once a day, or not, Android asked first if need be. */
    val onReminderChange: (Boolean) -> Unit = {},
    /** The time of day they're asked back, in minutes from midnight. */
    val onReminderTimeChange: (Int) -> Unit = {},
    /** Opens Android's page where a reminder is allowed to go on the minute. */
    val onReminderExact: () -> Unit = {},
    val onPlayingBarChange: (Boolean) -> Unit = {},
    /** How far ahead of the voice a line lights, one of [LINES_EARLY_STEPS]. */
    val onLinesEarlyChange: (Long) -> Unit = {},
    /** Floats the words over other apps now, asking Android first if need be. */
    val onFloat: () -> Unit = {},
    /** Visuals on or off behind the words; on asks for the microphone, which Android needs to share what plays. */
    val onVisualsChange: (Boolean) -> Unit = {},
    val onNextVisual: () -> Unit = {},
    /** Never shows the visual showing again. */
    val onDropVisual: () -> Unit = {},
    /** A visual on or off, by name, as Settings lists them. */
    val onVisualOnChange: (name: String, on: Boolean) -> Unit = { _, _ -> },
    val onSkipHeavyVisualsChange: (Boolean) -> Unit = {},
    /** How long each visual shows, or [VisualsSettings.NEVER]. */
    val onVisualsChangeEveryChange: (Long) -> Unit = {},
    /** How dark the ground over the visuals is; kept once [save]. */
    val onVisualsShadeChange: (shade: Float, save: Boolean) -> Unit = { _, _ -> },
    /** Opens the chosen song from the list of songs a typed name turned up. */
    val onPickSong: (MusicMetadata) -> Unit = {},
    /** Closes the list of songs. */
    val onDismissSongSearch: () -> Unit = {},
    val loadArtwork: suspend (String) -> ImageBitmap? = { null },
    val covers: Covers? = null
)

/** Switches between the main screen and settings; system back returns from settings. */
@Composable
@OptIn(ExperimentalTransitionApi::class)
internal fun CrosstuneScreen(state: UiState, actions: ScreenActions) {
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showPracticeList by rememberSaveable { mutableStateOf(false) }
    // A link from another app is about to open or show its result, so don't leave the user in settings.
    // The request is consumed once handled, so a rotation keeps settings open, while a restored process
    // that re-resolves a pending link still asks for it.
    LaunchedEffect(state.leaveSettings) {
        if (state.leaveSettings) {
            showSettings = false
            showPracticeList = false
            actions.onSettingsLeft()
        }
    }
    var openSource by rememberSaveable { mutableStateOf<String?>(null) }
    val licenseCache = rememberLicenseCache(showSettings && openSource == LICENSES_PAGE)
    // A link from another app on its way out shows just that, the fixes waiting till after.
    val fixes = state.fixes?.takeIf { !state.handingOff }
    val screen = screenOf(state, fixes, showSettings, showPracticeList)
    val playerFromWords = rememberPlayerFromWords(screen)
    // The app may have moved on to an ad or a video with no song. Back then goes to the card.
    val backToWords = playerFromWords.value && state.player?.songless == false
    val layers = remember { LayerSwipe() }
    updateLayerSwipe(layers, screen, state, fixes, showSettings, showPracticeList, actions, backToWords)
    // A song opened here goes with Back, back to Recent, and on a TV the remote to its row. One from another app
    // leaves Back to Android, which goes back to that app. First, so whatever is over the card goes before it.
    var closedSong by remember { mutableStateOf<String?>(null) }
    BackHandler(enabled = screen == Screen.MAIN && !state.idle && !state.fromAnotherApp) {
        // Only one Recent lists, as no row would take the remote and clear it otherwise.
        closedSong = state.link?.url?.takeIf { url -> state.phone == Phone.TV && state.history.any { it.link.url == url } }
        actions.onClear()
    }
    // Another song shown, the one put away no longer wants the remote, even if its row was hidden by a search.
    LaunchedEffect(state.idle) { if (!state.idle) closedSong = null }
    // Back from settings' own list; its pages go back to it first.
    CompositionLocalProvider(LocalLayerSwipe provides layers) { SwipedBack(enabled = showSettings) { showSettings = false } }
    val density = LocalDensity.current
    layers.distance = LocalWindowInfo.current.containerSize.height.toFloat().coerceAtLeast(1f)
    layers.flick = with(density) { 500.dp.toPx() }
    val kept = rememberSaveableStateHolder()
    val moving = rememberLayerTransition(screen, layers, state, actions, kept)
    val (focuses, overlays) = rememberRemoteScreenFocus(screen, layers, moving, isTv = state.phone == Phone.TV)
    val wordsAndPlayer = rememberWordsAndPlayer(actions, focuses, playerFromWords, backToWords, tv = state.phone == Phone.TV)
    CompositionLocalProvider(LocalCovers provides actions.covers, LocalMainFocus provides focuses.of(Screen.MAIN)) {
    // Covering another app, the screen is in a service's window, where a dialog's own window would crash Crosstune.
    WithOverlays(inside = state.phone == Phone.TV || !inAnActivity(), overlays, touch = state.phone != Phone.TV) {
    CompositionLocalProvider(LocalLayerSwipe provides layers) {
    rememberTransition(moving, label = "screen").AnimatedContent(
        transitionSpec = { screenTransition(layers) }
    ) { shown ->
        CompositionLocalProvider(LocalScreenFocus provides focuses.of(shown)) {
        kept.SaveableStateProvider(shown.name) {
            ScreenContent(
                shown = shown,
                state = state,
                actions = actions,
                wordsActions = wordsAndPlayer.words,
                playerBack = wordsAndPlayer.playerBack,
                openSource = openSource,
                onOpenSource = { openSource = it },
                licenseCache = licenseCache,
                closedSong = closedSong,
                onClosedSongFocused = { closedSong = null },
                onOpenSettings = { showSettings = true },
                onCloseSettings = { showSettings = false },
                onOpenPractice = { showPracticeList = true },
                onClosePractice = { showPracticeList = false }
            )
        }
        }
    }
    }
    // A link can ask where to go while the previous song's words are still open.
    // Wait for Android's list of installed apps before putting the choices in reach.
    if (state.showDestinationPicker && state.systemStateKnown) {
        DestinationPicker(state, actions.loadArtwork, onPick = actions.onOpenWith, onDismiss = actions.onDismissPicker)
    }
    state.notFoundOffer?.let { NotFoundDialog(it, state, actions) }
    }
    }
}

/**
 * On a TV, the player the words' song opened goes back up to the words with Back, as it was opened from them, rather than on down to
 * the card the remote never came from (Issue #1523): whether the player shown is one. Gone back to the words, or down to the card,
 * it's a player like any.
 */
@Composable
private fun rememberPlayerFromWords(screen: Screen): MutableState<Boolean> {
    val fromWords = rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(screen) { if (screen == Screen.LYRICS || screen == Screen.MAIN) fromWords.value = false }
    return fromWords
}

/** What the words do, whose song on a TV opens their player, and what Back from the player does: see [rememberPlayerFromWords]. */
private class WordsAndPlayer(val words: ScreenActions, val playerBack: () -> Unit)

@Composable
private fun rememberWordsAndPlayer(
    actions: ScreenActions,
    focuses: ScreenFocuses,
    fromWords: MutableState<Boolean>,
    backToWords: Boolean,
    tv: Boolean
): WordsAndPlayer {
    // The words' song on a TV opens their player on its main button, whatever the remote was on the last time a player showed.
    val wordsToPlayer = if (tv) remember(actions) {
        actions.copy(onLyricsToPlayer = {
            fromWords.value = true
            focuses.of(Screen.PLAYER).goBackTo(MAIN_FOCUS)
            actions.onLyricsToPlayer()
        })
    } else actions
    // Back up to the words, the remote lands on the song that opened the player. Said now, as the words were gone, song and all, by
    // the time the screen turned to the player, so nothing of theirs was noted as the remote's then.
    val playerBack = if (backToWords) remember(actions) {
        {
            focuses.of(Screen.LYRICS).goBackTo(LYRICS_SONG_TAG)
            actions.onPlayerLyrics()
        }
    } else actions.onClosePlayer
    return WordsAndPlayer(wordsToPlayer, playerBack)
}

/** What's shown, and so what Back goes back to, without what it closes. */
private fun screenOf(
    state: UiState,
    fixes: Fixes?,
    showSettings: Boolean,
    showPracticeList: Boolean,
    listening: Boolean = state.listening,
    step: Boolean = fixes?.need != null,
    fixList: Boolean = fixes?.list == true,
    settings: Boolean = showSettings,
    practice: Boolean = state.practice != null,
    practiceList: Boolean = showPracticeList
): Screen = when {
    // Listening, e.g. from a tile or a widget, it's in sight with a way to stop, whatever comes
    // after; so are the words it was for.
    listening -> Screen.LISTENING
    // Opened from anywhere, the steps show over it.
    step -> Screen.FIX_STEP
    fixList -> Screen.FIXES
    settings -> Screen.SETTINGS
    state.handingOff -> Screen.HANDOFF
    // Over the words, practice shows in their place, so they're as they were after.
    practice && state.lyricsFor == null -> Screen.PRACTICE
    state.lyricsFor != null -> Screen.LYRICS
    // Under the words it opens, as the song they're of.
    state.player != null -> Screen.PLAYER
    practiceList -> Screen.PRACTICE_LIST
    else -> Screen.MAIN
}

private fun updateLayerSwipe(
    layers: LayerSwipe,
    screen: Screen,
    state: UiState,
    fixes: Fixes?,
    showSettings: Boolean,
    showPracticeList: Boolean,
    actions: ScreenActions,
    playerFromWords: Boolean
) {
    layers.up = layerUp(screen, state, actions)
    val down = layerDown(screen, state, actions)
    layers.down = down
    layers.backTo = layerBackTo(screen, state, fixes, showSettings, showPracticeList, down, playerFromWords)
}

private fun layerUp(screen: Screen, state: UiState, actions: ScreenActions): Layer? = when {
    // The song's card is only made under its player once the swipe gets there, so one let go early leaves the card shown.
    screen == Screen.MAIN && state.playingNow != null -> Layer(Screen.PLAYER, actions.onPeekPlayingNow, back = actions.onClosePlayer, settled = actions.onOpenPlayingNow)
    // What names no song has no card to put under its player.
    screen == Screen.MAIN && state.playingUnnamed != null -> Layer(Screen.PLAYER, actions.onPeekPlayingUnnamed, back = actions.onClosePlayer)
    screen == Screen.PLAYER && state.player?.takeIf { !it.songless }?.song?.artist?.isNotBlank() == true -> Layer(Screen.LYRICS, actions.onPlayerLyrics, back = actions.onDismissLyrics)
    else -> null
}

private fun layerDown(screen: Screen, state: UiState, actions: ScreenActions): Layer? = when (screen) {
    Screen.LYRICS -> Layer(if (state.player != null) Screen.PLAYER else Screen.MAIN, actions.onDismissLyrics)
    Screen.PLAYER -> Layer(Screen.MAIN, actions.onClosePlayer)
    else -> null
}

private fun layerBackTo(
    screen: Screen,
    state: UiState,
    fixes: Fixes?,
    showSettings: Boolean,
    showPracticeList: Boolean,
    down: Layer?,
    playerFromWords: Boolean
): Screen? = when (screen) {
    Screen.LISTENING -> screenOf(state, fixes, showSettings, showPracticeList, listening = false)
    // Back to the list, when the step was opened from it.
    Screen.FIX_STEP -> screenOf(state, fixes, showSettings, showPracticeList, step = false)
    Screen.FIXES -> screenOf(state, fixes, showSettings, showPracticeList, fixList = false)
    Screen.SETTINGS -> screenOf(state, fixes, showSettings, showPracticeList, settings = false)
    Screen.PRACTICE -> screenOf(state, fixes, showSettings, showPracticeList, practice = false)
    Screen.PRACTICE_LIST -> screenOf(state, fixes, showSettings, showPracticeList, practiceList = false)
    // Only the player and the words have a layer below them. Back usually goes the same way as swiping down.
    else -> if (screen == Screen.PLAYER && playerFromWords) Screen.LYRICS else down?.to
}

@Composable
@OptIn(ExperimentalTransitionApi::class)
private fun rememberLayerTransition(
    screen: Screen,
    layers: LayerSwipe,
    state: UiState,
    actions: ScreenActions,
    kept: SaveableStateHolder
): SeekableTransitionState<Screen> {
    val moving = remember { SeekableTransitionState(screen) }
    // A change that isn't a swipe plays through; the finger holds the screens while it's on them.
    LaunchedEffect(screen, layers.to) {
        if (layers.to != null) return@LaunchedEffect
        moving.animateTo(screen, Motion.rise)
    }
    LaunchedEffect(layers) {
        snapshotFlow { Triple(layers.to, layers.fraction, layers.carryOn) }.collectLatest { (to, fraction, carryOn) ->
            if (to == null) return@collectLatest
            if (carryOn == null) {
                moving.seekTo(fraction, to)
            } else {
                moving.animateTo(if (carryOn) to else moving.currentState, Motion.rise)
                layers.finish()
            }
        }
    }
    // A screen the steps to fix something show over is found as it was once they close; any other
    // way back, a screen starts afresh, as it always has. Once the move has settled on the screen the
    // app is on: a screen come back to before the one left has gone is that same screen, kept as it
    // was, and one still shown would never be saved again. Settled is where the move is and where it's
    // going, both the app's screen. Not on wherever the move settles: one turned back midway passes
    // through where it was going, and Back can carry the screens down a layer and back up while the
    // screen stays put. Nor only where it is: turned back to where it started, it's there already
    // while still going to the screen left, which the screen turned to again just after would count
    // as settled on, with the first still shown.
    val settledOn = screen.takeIf { it == moving.currentState && it == moving.targetState }
    LaunchedEffect(settledOn) {
        if (settledOn == null || settledOn == Screen.FIX_STEP) return@LaunchedEffect
        Screen.entries.filter { it != settledOn }.forEach { kept.removeState(it.name) }
        // The words start afresh, with no line open to study, so the word looked up in the one that was goes too. Under the
        // steps, or through a turn of the phone or any rebuild of the app's screen, the card comes back, and its word with it.
        if (settledOn != Screen.LYRICS && state.word != null) actions.onDismissWord()
    }
    return moving
}

@Composable
@OptIn(ExperimentalTransitionApi::class)
private fun rememberRemoteScreenFocus(
    screen: Screen,
    layers: LayerSwipe,
    moving: SeekableTransitionState<Screen>,
    isTv: Boolean
): Pair<ScreenFocuses, Overlays> {
    // Back on a screen, with a remote, it goes back to what it was on there, once the screen left is gone.
    val focuses = remember { ScreenFocuses(screen) }
    // Noted as the app turns to another screen, while the remote is still on what it was on, with
    // where each screen goes back to, as one at the same depth, like settings under the fix list, can be.
    val backOf = remember { mutableMapOf<Screen, Screen?>() }
    SideEffect {
        focuses.turnTo(screen)
        backOf[screen] = layers.backTo
    }
    var settled by remember { mutableStateOf(screen) }
    // The screen come back to under a dialog or sheet, which keeps the remote till it's put away. Then the remote goes
    // back where it was on that screen, where the last one put away had no opener of its own to give it back to; and
    // then what gives it somewhere once that's gone, like the song picker giving it to the field, has the last word.
    var waiting by remember { mutableStateOf<Screen?>(null) }
    val overlays = rememberOverlays { own ->
        val back = waiting
        waiting = null
        !own && back != null && focuses.of(back).restore()
    }
    val remote by rememberUpdatedState(isTv)
    LaunchedEffect(moving.currentState) {
        val from = settled
        val now = moving.currentState
        settled = now
        // The words sink into their song's player whether it was under them or their song opened it as they went (Issue #1523).
        val back = now == backOf[from] || from == Screen.LYRICS && now == Screen.PLAYER
        if (!remote || !back) return@LaunchedEffect
        // Not by whether something has it, as Android hands it to the link field once what had it is gone.
        // A station's player, as it closes, makes the bar what it goes back to.
        if (overlays.any) waiting = now else focuses.of(now).restore()
    }
    // On the move to another screen, the one left has nothing to wait for.
    LaunchedEffect(moving.targetState) { if (moving.targetState != waiting) waiting = null }
    return focuses to overlays
}

private fun AnimatedContentTransitionScope<Screen>.screenTransition(layers: LayerSwipe): ContentTransform = when {
    // Setup and a link on its way out aren't places in the app, so they fade rather than slide.
    // The words rise over the song they're of, and sink back into it.
    initialState in RISING || targetState in RISING -> rise(up = targetState.depth > initialState.depth)
    initialState.depth < 0 || targetState.depth < 0 -> swap()
    // Swiped back, the screen goes with the finger.
    layers.backing -> slideAway()
    else -> slideAlong(forward = targetState.depth > initialState.depth)
}

@Composable
private fun ScreenContent(
    shown: Screen,
    state: UiState,
    actions: ScreenActions,
    /** What the words do, whose song on a TV opens a player that goes back up to them. */
    wordsActions: ScreenActions,
    /** What Back does from the player. */
    playerBack: () -> Unit,
    openSource: String?,
    onOpenSource: (String?) -> Unit,
    licenseCache: LicenseCache?,
    closedSong: String?,
    onClosedSongFocused: () -> Unit,
    onOpenSettings: () -> Unit,
    onCloseSettings: () -> Unit,
    onOpenPractice: () -> Unit,
    onClosePractice: () -> Unit
) {
    // if/else rather than an exhaustive when, which compiles an unreachable branch into composables.
    if (shown == Screen.FIX_STEP) {
        FixStepPage(state, actions)
    } else if (shown == Screen.FIXES) {
        FixesPage(state, actions)
    } else if (shown == Screen.SETTINGS) {
        SettingsScreen(
            state, actions, onBack = onCloseSettings, openSource = openSource,
            onOpenSource = onOpenSource, licenseCache = licenseCache
        )
    } else if (shown == Screen.HANDOFF) {
        Handoff(state, actions)
    } else if (shown == Screen.LISTENING) {
        ListeningScreen(actions)
    } else if (shown == Screen.LYRICS) {
        LyricsScreen(state, wordsActions)
    } else if (shown == Screen.PLAYER) {
        PlayerScreen(state, actions, onBack = playerBack)
    } else if (shown == Screen.PRACTICE) {
        PracticeScreen(state, actions)
    } else if (shown == Screen.PRACTICE_LIST) {
        PracticeList(state, actions, onBack = onClosePractice)
    } else {
        CompositionLocalProvider(LocalClosedSong provides closedSong?.let { url -> ClosedSong(url, onClosedSongFocused) }) {
            MainScreen(state, actions, onOpenSettings = onOpenSettings, onOpenPractice = onOpenPractice)
        }
    }
}

/** What fills the window, each with how deep it is, so moving deeper and coming back slide opposite ways. */
internal enum class Screen(val depth: Int) {
    HANDOFF(-1), LISTENING(-1), MAIN(0), PLAYER(1), SETTINGS(1), PRACTICE_LIST(1), FIXES(1), LYRICS(2), PRACTICE(2), FIX_STEP(3)
}

/** Screens that rise over the one under them, and sink back into it. */
private val RISING = setOf(Screen.LYRICS, Screen.PLAYER)

// if/else rather than an exhaustive when, which compiles an unreachable branch into composables.
@Composable
internal fun Destination.label(): String =
    if (this is Destination.Service) {
        build?.let { buildLabel(service, it) } ?: stringResource(service.labelRes)
    } else if (this is Destination.Alternative) {
        frontend.label
    } else {
        (this as Destination.Custom).name
    }

@Composable
internal fun Destination.openLabel(): String =
    if (this is Destination.Service && build == null) stringResource(service.openLabelRes) else stringResource(R.string.open_in_custom, label())

/**
 * The music app [packageName] named as [Destination.label] names it: its service's name, or a patched build's own, e.g.
 * "YT Music Morphe"; null when it's no service's app.
 */
@Composable
internal fun musicAppLabel(packageName: String?): String? {
    val service = MusicService.ofPackage(packageName) ?: return null
    return packageName?.takeIf { it != service.packageName }?.let { buildLabel(service, it) } ?: stringResource(service.labelRes)
}

/**
 * A patched [build] of [service] named as Android shows it, e.g. "YT Music Morphe", as it has no name of ours, or null if
 * it's not installed. One left with its service's app's own name, beside that app, gets a word to tell the two apart.
 */
@Composable
private fun buildLabel(service: MusicService, build: String): String? {
    val label = appLabel(build) ?: return null
    return if (label == appLabel(service.packageName)) "$label ${MusicService.buildName(build)}" else label
}

/** The name Android gives the app [packageName], or null if it's not installed. */
@Composable
private fun appLabel(packageName: String): String? {
    val packageManager = LocalContext.current.packageManager
    return remember(packageName) { runCatching { packageManager.getApplicationInfo(packageName, 0).loadLabel(packageManager).toString() }.getOrNull() }
}

/**
 * The [bottom] of [all], or all of it but the bottom. Read as it's laid out, as [all] is: a scaffold's changes with its
 * bars as they're laid out, so read as the page is composed, it would be a frame behind them.
 */
private class Sides(private val all: PaddingValues, private val bottom: Boolean) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection) = if (bottom) 0.dp else all.calculateLeftPadding(layoutDirection)
    override fun calculateTopPadding() = if (bottom) 0.dp else all.calculateTopPadding()
    override fun calculateRightPadding(layoutDirection: LayoutDirection) = if (bottom) 0.dp else all.calculateRightPadding(layoutDirection)
    override fun calculateBottomPadding() = if (bottom) all.calculateBottomPadding() else 0.dp
}

/**
 * The room under a page's end: [nav] tall, to clear the navigation bar, and a [gap] over it, where the page, [shown] at
 * once, holds its [last] row too. Where it can't, the gap gives way as far as that row needs, never the navigation bar.
 */
internal fun endRoom(gap: Int, nav: Int, last: Int, shown: Int): Int = nav + (shown - nav - last).coerceIn(0, gap)

/** Recent and Play all can both end the page. Leave enough room to scroll either one fully into view. */
@Stable
internal class PageEnd {
    val heights = androidx.compose.runtime.mutableStateMapOf<Any, Int>()
    val last: Int get() = heights.values.maxOrNull() ?: 0
}
internal val LocalPageEnd = staticCompositionLocalOf { PageEnd() }

@Composable
internal fun Modifier.lastRow(): Modifier {
    val end = LocalPageEnd.current
    val row = remember { Any() }
    DisposableEffect(end, row) { onDispose { end.heights.remove(row) } }
    return onSizeChanged { end.heights[row] = it.height }
}

/** The room at the top of the main page, over the first thing on it. */
private val MainPageTop = 8.dp

/** The room each side of a [Page], between its column and the window's edges on a phone. */
private val PageGutter = 16.dp

/** Page scaffold shared by every screen: a flat top bar (none when [title] is null) and a centered, scrollable column. */
@Composable
internal fun Page(
    title: String?,
    titleLeading: (@Composable () -> Unit)? = null,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    /** Pass the step's scroll state so each setup step starts at the top. */
    scrollState: ScrollState = rememberScrollState(),
    /** Told the room the page has under its top bar, whatever's at the bottom, keyboard or not. */
    room: Modifier = Modifier,
    /** Laid out around the page's scroll, so it can scroll it once it's measured, before it's placed. */
    scrolling: Modifier = Modifier,
    /** What the bars at the bottom take wherever the top bar is, for where it goes; all of them as they're laid out when null. */
    bottomBars: (() -> Int)? = null,
    /** The least room the page keeps under its top bar, pinned. */
    keeps: () -> Int = { 0 },
    content: @Composable () -> Unit
) {
    var shown by remember { mutableIntStateOf(0) }
    val end = remember { PageEnd() }
    val pinned = { room: Int, bar: Int, laidOut: Int ->
        // And room for its last row, as the last song in Recent, to show whole.
        topBarPinned(room - (bottomBars?.invoke() ?: laidOut), bar, maxOf(keeps(), end.last))
    }
    PageFrame(title, titleLeading, navigationIcon, actions, bottomBar, snackbarHost, floatingActionButton, room, PageScroll(scrollState), pinned) { top, entered ->
        // How much of the page is in sight at once.
        Spacer(Modifier.fillMaxHeight().onSizeChanged { shown = it.height })
        Column(
            modifier = Modifier
                .widthIn(max = ContentMaxWidth)
                .fillMaxWidth()
                .then(scrolling)
                .then(entered)
                .verticalScroll(scrollState)
                .padding(start = PageGutter, end = PageGutter)
        ) {
            top()
            CompositionLocalProvider(LocalPageEnd provides end, LocalFormPage provides scrollState) { content() }
            // Room under the last row, clear of the navigation bar where no bar at the bottom of the screen already is:
            // what's measured under it is what the bars at the bottom haven't taken of it.
            Spacer(
                Modifier
                    .layout { measurable, constraints ->
                        val nav = measurable.measure(constraints).height
                        layout(0, endRoom(32.dp.roundToPx(), nav, end.last, shown)) {}
                    }
                    .windowInsetsBottomHeight(WindowInsets.navigationBars)
            )
        }
    }
}

/** [Page] for a long list, of which only what's on screen is drawn. */
@Composable
internal fun LazyPage(
    title: String,
    navigationIcon: @Composable () -> Unit,
    listState: LazyListState,
    keeps: Int = 0,
    content: LazyListScope.() -> Unit
) {
    val scroll = remember(listState) { PageScroll(listState) }
    val pinned = { room: Int, bar: Int, bottom: Int -> topBarPinned(room - bottom, bar, keeps) }
    PageFrame(title, null, navigationIcon, {}, {}, {}, {}, Modifier, scroll, pinned) { top, entered ->
        LazyColumn(
            modifier = Modifier.widthIn(max = ContentMaxWidth).fillMaxWidth().then(entered),
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 32.dp),
            // Keep the bar's place even at zero height, so a resize never renumbers the works.
            content = remember(content) {
                { item { top() }; content() }
            }
        )
    }
}

/** How far the bar has scrolled with the page, and how to bring it back for the remote. */
private class PageScroll private constructor(val offset: (Int) -> Int, val toTop: suspend () -> Unit) {
    constructor(state: ScrollState) : this({ state.value }, { state.animateScrollTo(0) })

    constructor(state: LazyListState) : this(
        { bar -> if (state.firstVisibleItemIndex == 0) state.firstVisibleItemScrollOffset else bar },
        { state.animateScrollToItem(0) }
    )
}

/** Where a page's top bar is: how much of the page's top it takes as it scrolls with the page, none while pinned. */
@Stable
private class TopBarInPage {
    var height by mutableIntStateOf(0)

    /** The page's scroll it moves with, null while pinned. */
    var scroll: PageScroll? = null

    /**
     * Whether the keyboard leaves it no room over the page, and the window none beside it, as [givesWayTo] says: it then
     * scrolls with the page.
     */
    var withKeyboard by mutableStateOf(false)

    /** The page, where the remote goes down from the top bar while it's in the page, over it. */
    val page = FocusRequester()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PageFrame(
    title: String?,
    titleLeading: (@Composable () -> Unit)?,
    navigationIcon: @Composable () -> Unit,
    actions: @Composable () -> Unit,
    bottomBar: @Composable () -> Unit,
    snackbarHost: @Composable () -> Unit,
    floatingActionButton: @Composable () -> Unit,
    room: Modifier,
    /** The page's scroll, which the top bar moves with where it isn't pinned. */
    pageScroll: PageScroll,
    /**
     * Whether the top bar stays pinned, given the room under the window's top, the bar's height, and what the bars at the
     * bottom take as they're laid out.
     */
    pinned: (room: Int, bar: Int, bottom: Int) -> Boolean,
    /** The page, which leaves the top bar its [top] room at its start, as the bar scrolls with it, and is [entered] around its scroll. */
    body: @Composable (top: @Composable () -> Unit, entered: Modifier) -> Unit
) {
    val top = remember { TopBarInPage() }
    val scope = rememberCoroutineScope()
    val barHeight = remember { mutableIntStateOf(0) }
    val short = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < ShortWindow
    val titleText: @Composable (String) -> Unit = { title ->
        if (short) ShortWindowTitle(title, MaterialTheme.typography.titleLarge) else LabelText(title, style = MaterialTheme.typography.titleLarge)
    }
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = snackbarHost,
        bottomBar = bottomBar,
        floatingActionButton = floatingActionButton,
        floatingActionButtonPosition = FabPosition.Center
    ) { innerPadding ->
        // One top bar, pinned or moved with the page as it's laid out, so its place is known with the page's room, on the
        // first frame, and the remote on one of its buttons stays there as it moves.
        Layout(
            contents = listOf(
                {
                    if (title != null) {
                        Surface(
                            modifier = Modifier
                                .givesWayTo(WindowInsets.ime, keeps = TopAppBarDefaults.windowInsets, page = ContentMaxWidth, full = barHeight, top = top)
                                // Over the page, the page isn't under it for the remote to find: it's sent there.
                                .focusProperties { down = if (top.scroll != null) top.page else FocusRequester.Default }
                                // Scrolled out of sight with the page, the remote going to it brings it back.
                                .onFocusChanged { focus ->
                                    top.scroll?.takeIf { focus.hasFocus }?.let { scroll -> scope.launch { scroll.toTop() } }
                                },
                            color = MaterialTheme.colorScheme.surface
                        ) {
                            // A large title can use another row without covering the page or losing its ending.
                            LeadAndWords(
                                lead = { Box { navigationIcon() } },
                                modifier = Modifier.fillMaxWidth()
                                    .windowInsetsPadding(TopAppBarDefaults.windowInsets)
                                    .heightIn(min = 64.dp)
                                    .padding(horizontal = 4.dp, vertical = 8.dp)
                            ) {
                                LabelAndValue(label = {
                                    if (titleLeading != null) {
                                        LeadAndWords(lead = { Box { titleLeading() } }) { titleText(title) }
                                    } else {
                                        titleText(title)
                                    }
                                }) { Row { actions() } }
                            }
                        }
                    }
                },
                {
                    Box(
                        modifier = Modifier
                            .then(room)
                            .padding(Sides(innerPadding, bottom = true))
                            .imePadding(),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        body({ Layout({}) { _, _ -> layout(0, top.height) {} } }, Modifier.focusRequester(top.page))
                    }
                }
            ),
            modifier = Modifier
                .fillMaxSize()
                .padding(Sides(innerPadding, bottom = false))
                .consumeWindowInsets(innerPadding)
                .clipToBounds()
        ) { (bars, pages), constraints ->
            val bar = bars.firstOrNull()?.measure(constraints.copy(minHeight = 0))
            val height = bar?.height ?: 0
            val scroll = pageScroll.takeIf { top.withKeyboard || !pinned(constraints.maxHeight, height, innerPadding.calculateBottomPadding().roundToPx()) }
            top.scroll = scroll
            top.height = if (scroll != null) height else 0
            val page = pages.first().measure(Constraints.fixed(constraints.maxWidth, constraints.maxHeight - height + top.height))
            layout(constraints.maxWidth, constraints.maxHeight) {
                page.place(0, height - top.height)
                bar?.place(0, -(scroll?.offset(height) ?: 0))
            }
        }
    }
}

/**
 * Whether a page's top bar, [bar] tall, stays pinned, in the [room] between the window's top and the bars at the bottom
 * that stay there wherever it is: so long as the page under it keeps a third of that room, and what it [keeps]. Otherwise
 * it scrolls with the page, as in a very short window at a large font. None of it depends on where the bar is, so it
 * never goes back and forth.
 */
internal fun topBarPinned(room: Int, bar: Int, keeps: Int): Boolean = bar == 0 || (room - bar).let { it * 3 >= room && it >= keeps }

/**
 * [width] wide, out over the page's gutters, centered where the page's column is narrower: as wide as the window's
 * room between its sides, as what's pinned is.
 */
internal fun Modifier.asWideAs(width: () -> Int): Modifier = layout { measurable, constraints ->
    val wide = width()
    val placeable = measurable.measure(constraints.copy(minWidth = wide, maxWidth = wide))
    layout(constraints.maxWidth, placeable.height) { placeable.place((constraints.maxWidth - wide) / 2, 0) }
}

/**
 * A page's top bar, out of the way while the [keyboard] leaves the page under it less room than the bar
 * itself takes, as in a window wide and short, like a phone on its side: the field typed in shows over
 * the keyboard rather than the title alone. Gone, the page frame still keeps the room it [keeps] over the
 * page, the status bar's, as the page goes under it. With the keyboard down, or room enough, it stays.
 *
 * Where the window is wider than the [page], the bar goes beside it instead, in the room at its start, if
 * the bar fits there at its narrowest: its back arrow and actions stay in reach, for a remote, a keyboard
 * or the screen reader, and its title is still read, with nothing over the page (Issue #1555).
 *
 * Where it doesn't, as in a split screen both short and narrow, the bar goes into the [top] of the page and
 * scrolls with it: the field typed in scrolls into sight under it, and the arrow is a scroll back up away,
 * or a press of the remote, which brings it back (Issue #1625).
 */
private fun Modifier.givesWayTo(keyboard: WindowInsets, keeps: WindowInsets, page: Dp, full: MutableIntState, top: TopBarInPage): Modifier = layout { measurable, constraints ->
    val covered = keyboard.getBottom(this)
    // How tall it is across the whole window, as it was last laid out there: once that's known, it's laid out again.
    val tall = full.intValue
    // The page frame already leaves room for the status bar above this layout, so it and the bar are what the page gives up.
    val kept = keeps.getTop(this)
    val stays = covered == 0 || constraints.maxHeight - covered - tall >= tall + kept
    val beside = (constraints.maxWidth - page.roundToPx()) / 2
    val fits = !stays && beside >= measurable.minIntrinsicWidth(constraints.maxHeight)
    top.withKeyboard = !stays && !fits
    if (!fits) {
        val bar = measurable.measure(constraints)
        if (stays) full.intValue = bar.height
        return@layout layout(bar.width, bar.height) { bar.place(0, 0) }
    }
    val bar = measurable.measure(Constraints(maxWidth = beside))
    // Over the start of the page's room, where the page draws nothing.
    layout(constraints.maxWidth, 0) { bar.placeRelative(0, 0) }
}

/** Under this, a window is short, as Android's window size classes have it: a phone on its side, or half a split screen. */
private val ShortWindow = 480.dp

/** Filling in a linked card's details doesn't replace the card or the control the remote is on. */
private val UiState.resultCardKey: Any?
    get() = result?.let { link?.url ?: it.copy(tracks = emptyList()) }

private val UiState.showsSongSearch: Boolean
    get() = isSearchingSongs || songSearch.isNotEmpty() || songSearchQuery.isNotBlank()

/** At the bottom, unless it's the song shown or it's turned off; not while a link is typed in. */
private fun UiState.playingBarContent(): Any? {
    val barOpen = playingBar && error == null && !isLoading && !listening &&
        (linkText.isBlank() || (result != null && linkText == link?.url))
    if (!barOpen) return null
    return playingNow ?: playingUnnamed
}

@Composable
private fun MainScreen(state: UiState, actions: ScreenActions, onOpenSettings: () -> Unit, onOpenPractice: () -> Unit) {
    // Only while a name is being looked up: a song picked or dismissed leaves nothing to show.
    if (state.showsSongSearch) {
        SongSearchSheet(state, actions.loadArtwork, actions.onPickSong, actions.onDismissSongSearch, actions.onPlaylistFromSearch)
    }
    val snackbar = remember { SnackbarHostState() }
    val undo = state.historyUndo
    if (undo != null) HistoryUndoEffect(undo, actions, snackbar)
    var pageHeight by remember { mutableIntStateOf(0) }
    var mainButtonShown by remember { mutableStateOf(true) }
    val songList = state.result?.takeIf { state.isSongList }
    val bar = state.playingBarContent()
    // What an app plays with no song named is listened to only while its bar is on screen.
    val naming = bar is PlayingUnnamed
    DisposableEffect(naming) {
        actions.onPlayingBarInSight(naming)
        onDispose { actions.onPlayingBarInSight(false) }
    }
    val toFix = state.toFix.takeIf { !state.firstAsks } ?: 0
    val scroll = rememberScrollState()
    val linkFocus = remember { FocusRequester() }
    val fixPlace = rememberFixBarPlace(shown = toFix > 0, playing = bar != null, scroll = scroll, next = linkFocus)
    val fixBarInPage = toFix > 0 && fixPlace.inPage
    val nav = WindowInsets.navigationBars.getBottom(LocalDensity.current)
    val floats = songList != null && pageHeight >= with(LocalDensity.current) { (PlayButtonRoom * 2).roundToPx() }
    Page(
        title = stringResource(R.string.app_name),
        titleLeading = { AppLogo() },
        actions = { MainTopActions(state, actions, onOpenPractice, onOpenSettings) },
        bottomBar = { MainBottomBar(toFix, fixBarInPage, bar, fixPlace, actions) },
        snackbarHost = { UndoHost(snackbar) },
        floatingActionButton = { if (floats) PlayButton(songList, state, actions, visible = !mainButtonShown) },
        scrollState = scroll,
        room = fixPlace.page,
        scrolling = fixPlace.scrolling.onSizeChanged { pageHeight = it.height },
        // What's playing stays at the bottom, or the navigation bar does. The bar of things to fix can go into the page,
        // so it isn't counted there, but the page keeps room for all of it.
        bottomBars = { if (bar != null) fixPlace.playingHeight else nav },
        keeps = { if (toFix > 0) fixPlace.height else 0 }
    ) {
        // The empty hint below says what the app does, so there's no tagline above it.
        Spacer(Modifier.height(MainPageTop).then(fixPlace.top))
        // Where pinned it would leave the page too little room, it's the first thing on the page instead.
        if (fixBarInPage) FixBar(toFix, actions.onOpenFixes, modifier = fixPlace.inPageBar)
        UpdateNotice(state, actions)
        // The remote's way to the field from outside it, as when the bar of things to fix goes from under it.
        // A column, as the field and its button below it are laid out one under the other, as in the page.
        Column(Modifier.focusRequester(linkFocus)) { LinkField(state, actions) }
        StatusSection(state, actions)
        MainResultSection(state, actions, onMainButtonShown = { shown -> mainButtonShown = shown })

        // Before anything's been opened, what Android has to allow is asked here, saying what each gets you.
        AnimatedVisibility(visible = state.firstAsks, enter = fadeIn(Motion.fadeIn), exit = fadeOut(Motion.fadeOut)) {
            FirstAsks(state, actions)
        }
        AnimatedVisibility(visible = state.idle && state.history.isEmpty() && !state.firstAsks, enter = fadeIn(Motion.fadeIn), exit = fadeOut(Motion.fadeOut)) {
            Text(
                text = stringResource(R.string.empty_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 32.dp)
            )
        }
        MainHistorySection(state, actions)
        // Leave the last song clear of Play all. Where it and Undo can't stack, put Play all at the end instead.
        songList?.let { PlaylistEnd(it, state, actions, floats, visible = !mainButtonShown) }
    }
}

@Composable
private fun HistoryUndoEffect(undo: HistoryUndo, actions: ScreenActions, snackbar: SnackbarHostState) {
    val clearedMessage = stringResource(if (undo.removedOne) R.string.history_removed else R.string.history_cleared)
    val undoLabel = stringResource(R.string.undo_button)
    // Each removal or clear gets its own offer, replacing one still showing.
    LaunchedEffect(undo) {
        val result = snackbar.showSnackbar(clearedMessage, actionLabel = undoLabel, duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) actions.onUndoClearHistory() else actions.onForgetClearedHistory()
    }
}

@Composable
private fun MainTopActions(state: UiState, actions: ScreenActions, onOpenPractice: () -> Unit, onOpenSettings: () -> Unit) {
    // The words of what's playing, which open over everything rather than look a link up, so they're not in the field.
    IconButton(onClick = actions.onLyricsNow, enabled = !state.isLoading && !state.isMatching, modifier = Modifier.returnsFocus(Screen.LYRICS)) {
        AppIcon(R.drawable.ic_lyrics, contentDescription = stringResource(R.string.tile_lyrics_label))
    }
    // Saved lines, a tap from what there is to practise, with how many are due.
    if (state.savedLines.any { it.practisable }) {
        PracticeButton(state.savedLines.cardsDueCount(System.currentTimeMillis(), state.cardTypes), onOpenPractice)
    }
    IconButton(onClick = onOpenSettings, modifier = Modifier.returnsFocus(Screen.SETTINGS)) {
        AppIcon(R.drawable.ic_settings, contentDescription = stringResource(R.string.settings_button))
    }
}

@Composable
private fun MainBottomBar(toFix: Int, fixBarInPage: Boolean, bar: Any?, fixPlace: FixBarPlace, actions: ScreenActions) {
    // Scaffold uses the taller of the two, keeping Undo and Play all above navigation even as the bars disappear.
    Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
    Column {
        if (!fixBarInPage) {
            AnimatedVisibility(visible = toFix > 0, enter = Motion.appear, exit = Motion.disappear) {
                // Clear of the window's sides as the page is, so it's as wide, and as tall, as in the page.
                val sides = Modifier.windowInsetsPadding(ScaffoldDefaults.contentWindowInsets.only(WindowInsetsSides.Horizontal))
                FixBar(toFix, actions.onOpenFixes, modifier = sides.then(if (bar == null) Modifier.navigationBarsPadding() else Modifier).then(fixPlace.pinnedBar))
            }
        }
        AnimatedVisibility(visible = bar != null, enter = Motion.appear, exit = Motion.disappear) {
            // Kept while it fades out, as the song goes when it's tapped.
            val shown = remember { mutableStateOf(bar) }
            if (bar != null) shown.value = bar
            PlayingMeasured(fixPlace) {
                when (val now = shown.value) {
                    is NowPlaying -> NowPlayingBar(now, actions)
                    is PlayingUnnamed -> UnnamedBar(now, actions)
                }
            }
        }
    }
}

@Composable
private fun MainResultSection(state: UiState, actions: ScreenActions, onMainButtonShown: (Boolean) -> Unit) {
    // A new result grows in where the last one was. Details found meanwhile fill in where they are.
    AnimatedContent(targetState = state.resultCardKey to state.result, contentKey = { it.first }, transitionSpec = { swap() }, label = "result") { (_, result) ->
        result?.let {
            Column {
                ResultCard(it, state, actions, onMainButtonShown = onMainButtonShown)
                if (it.tracks.isNotEmpty()) PlaylistSongs(it, state, actions)
            }
        }
    }
}

@Composable
private fun MainHistorySection(state: UiState, actions: ScreenActions) {
    // The song on screen isn't listed again right below it.
    val history = state.history.filterNot { state.result != null && it.link.url == state.link?.url }
    // So the Recent row the remote opened a song from goes, and Android would put the remote anywhere,
    // as on the top bar's buttons: it goes to that song's main button, or Open while Play can't be pressed.
    // Only for the song it opened: a ▶ that goes straight to the user's app leaves the remote on it.
    var toCard by remember { mutableStateOf<String?>(null) }
    val screenFocus = LocalScreenFocus.current
    val focusCard = { listOf(MAIN_FOCUS, OPEN_FOCUS).any { screenFocus?.run { goBackTo(it); restore() } == true } }
    LaunchedEffect(toCard, state.result, state.isMatching, state.isLoading) {
        val url = toCard ?: return@LaunchedEffect
        if (!state.isLoading && (state.result == null || state.link?.url != url)) toCard = null
        // The card's buttons may be placed only on the next frame, so it tries once more then.
        else if (!state.isLoading && (focusCard() || run { withFrameNanos {}; focusCard() })) toCard = null
    }
    val recent = remember(actions, state.phone) {
        if (state.phone != Phone.TV) actions else actions.copy(
            onHistoryEntryClick = { toCard = it.link.url; actions.onHistoryEntryClick(it) },
            onHistoryOpen = { toCard = it.link.url; actions.onHistoryOpen(it) }
        )
    }
    // Keyed on whether there's any, so clearing it fades the last list out rather than an empty one.
    AnimatedContent(targetState = history, contentKey = { it.isEmpty() }, transitionSpec = { fade() }, label = "history") { shown ->
        if (shown.isNotEmpty()) Column { HistorySection(shown, state, recent) }
    }
}

/**
 * The song a music app plays right now, or has paused: its buttons, where it is, and a tap opens its player. It reads
 * only what it's handed, so it's never recomposed alone; [PlayingBar] is, as what it shows moves on.
 */
@Composable
@NonRestartableComposable
private fun NowPlayingBar(now: NowPlaying, actions: ScreenActions) {
    val song = now.song
    val following = now.following
    PlayingBar(
        song.title, listOfNotNull(song.artist.takeIf { it.isNotBlank() }, following?.app).joinToString(" · "), song.artworkUrl,
        following, following?.durationMs ?: song.lengthMs, actions.onOpenPlayingNow, actions
    )
}

/**
 * What an app plays while it names no song, e.g. a radio station: the song heard in it, which a tap
 * shows like a link when that's safe, or until one is, what the app calls it, e.g. the station, never
 * as a song. Its buttons and where it is are the app's, as for a song. Never recomposed alone, as [NowPlayingBar] isn't.
 */
@Composable
@NonRestartableComposable
private fun UnnamedBar(now: PlayingUnnamed, actions: ScreenActions) {
    val song = now.confirmedQueueSong ?: now.heard?.metadata
    // The app's name as following it has it too, as both are from its package.
    val app = now.playing.label
    val name = song?.title ?: now.playing.name ?: app.orEmpty()
    val artist = song?.artist?.takeIf { it.isNotBlank() && it != name }
    val heardNearby = now.heard?.inRoom == true
    val credit = if (heardNearby) {
        listOfNotNull(stringResource(R.string.player_heard_nearby), artist)
    } else listOfNotNull(artist, app?.takeIf { it.isNotBlank() && it != name })
    PlayingBar(
        name, credit.joinToString(" · "),
        song?.artworkUrl ?: now.playing.artworkUrl, now.following, now.following?.durationMs, actions.onOpenPlayingUnnamed, actions,
        byLineMaxLines = if (heardNearby) 3 else 1,
        transport = now.canControl
    )
}

/**
 * The bar at the bottom with what an app plays: [title] over [byLine], its cover, the app's buttons,
 * and how far it is when [duration] is known. A tap does [onOpen]; swiped up, it opens the player.
 */
@Composable
private fun PlayingBar(
    title: String,
    byLine: String,
    cover: String?,
    following: Following?,
    duration: Long?,
    onOpen: () -> Unit,
    actions: ScreenActions,
    byLineMaxLines: Int = 1,
    transport: Boolean = true
) {
    val playing = following?.clock?.playing != false
    // The buttons sit inside the bar's own tap target, where a remote's search from the bar never looks.
    val bar = remember { FocusRequester() }
    val playPause = remember { FocusRequester() }
    Surface(
        onClick = onOpen,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().testTag(NOW_PLAYING_TAG).swipeLayers()
            .focusRequester(bar).returnsFocus(Screen.PLAYER).then(if (transport) Modifier.focusProperties { right = playPause } else Modifier)
    ) {
        Column(modifier = Modifier.navigationBarsPadding()) {
            Row(
                modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp).widthIn(max = ContentMaxWidth),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CoverArt(cover, actions.loadArtwork, size = 48.dp)
                Column(modifier = Modifier.padding(start = 12.dp, end = 8.dp).weight(1f)) {
                    Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        byLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = byLineMaxLines,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (transport) {
                    IconButton(
                        onClick = actions.onPlayingNowPlayPause,
                        modifier = Modifier.size(52.dp).focusRequester(playPause).focusProperties { left = bar }
                    ) {
                        val (icon, label) = if (playing) R.drawable.ic_pause to R.string.lyrics_pause else R.drawable.ic_play to R.string.lyrics_play
                        AppIcon(icon, contentDescription = stringResource(label))
                    }
                    IconButton(onClick = actions.onPlayingNowSkip, enabled = following?.canSkipNext != false, modifier = Modifier.size(52.dp)) {
                        AppIcon(R.drawable.ic_skip_next, contentDescription = stringResource(R.string.lyrics_next_song))
                    }
                }
            }
            if (following != null && duration != null) PlayedSoFar(following, duration)
        }
    }
}

/**
 * How far into the song a music app is, as a thin line. It moves a step at a time, each about as wide
 * as the eye can tell on so thin a line, and it's a layer of its own read only where it's drawn: the
 * song moving on draws this line again, and never the bar's name, cover and buttons, or the screen.
 */
@Composable
private fun PlayedSoFar(following: Following, duration: Long) {
    val step = (duration / PLAYED_STEPS).coerceAtLeast(POSITION_STEP_MS)
    val position = whilePlaying(following, step, { it - it % step + step }) { it - it % step }
    LinearProgressIndicator(progress = { (position.value.toFloat() / duration).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(2.dp).graphicsLayer())
}

/** How many steps the bar's line takes through a song. */
private const val PLAYED_STEPS = 500

/**
 * What the user sees while a link from another app is on its way out: the song once known, where
 * it's going, and a way to stop and stay in Crosstune instead.
 */
@Composable
private fun Handoff(state: UiState, actions: ScreenActions) {
    val result = state.result
    Page(title = null) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 120.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // The logo gives way to the song as soon as it's known.
            AnimatedContent(targetState = result, transitionSpec = { swap() }, label = "handoff") { shown ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (shown != null) {
                        CoverArt(shown.artworkUrl, actions.loadArtwork, size = 160.dp)
                        Text(
                            text = shown.title,
                            style = MaterialTheme.typography.titleLarge,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 24.dp)
                        )
                        if (shown.artist.isNotBlank()) {
                            Text(
                                text = shown.artist,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    } else {
                        AppLogo(size = 64.dp)
                    }
                }
            }
            LinearProgressIndicator(
                modifier = Modifier
                    .padding(top = 32.dp)
                    .widthIn(max = 240.dp)
                    .fillMaxWidth()
            )
            Text(
                text = if (result == null) {
                    stringResource(R.string.loading_text)
                } else {
                    stringResource(if (state.afterLookup == AfterLookup.OPEN) R.string.handoff_opening else R.string.handoff_getting_link, state.resultDestination.label())
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(top = 12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
            TextButton(onClick = actions.onCancelHandoff, modifier = Modifier.padding(top = 24.dp)) {
                Text(stringResource(R.string.cancel_button))
            }
        }
    }
}

/** A newer Crosstune to update to: news rather than a problem, so it can be closed, until the next one. */
@Composable
private fun UpdateNotice(state: UiState, actions: ScreenActions) {
    val update = state.update?.takeIf { "update:${it.version}" !in state.dismissedNotices } ?: return
    val key = setOf("update:${update.version}")
    NoticeStrip(stringResource(R.string.notice_update, update.version), stringResource(R.string.update_button), actions.onUpdate) { actions.onDismissNotices(key) }
}

@Composable
private fun NoticeStrip(text: String, action: String, onAction: () -> Unit, onDismiss: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 52.dp)
                .padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppIcon(R.drawable.ic_info, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            )
            TextButton(onClick = onAction) { Text(action) }
            IconButton(onClick = onDismiss) {
                AppIcon(R.drawable.ic_close, contentDescription = stringResource(R.string.dismiss_button))
            }
        }
    }
}

/** Rounded field colors without an underline, shared by the link and recent search fields. */
@Composable
private fun pillTextFieldColors() = TextFieldDefaults.colors(
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent,
    disabledIndicatorColor = Color.Transparent,
    errorIndicatorColor = Color.Transparent,
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
)

/** One rounded field: paste when empty, clear once filled; the keyboard's Go button looks it up. */
@Composable
private fun LinkField(state: UiState, actions: ScreenActions) {
    val busy = state.isLoading || state.isMatching
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    // The keyboard would cover the result, so it goes once the link is looked up.
    val resolve = {
        keyboard?.hide()
        focus.clearFocus()
        actions.onResolve()
    }
    // A TV puts the remote on the field as it opens, and its keyboard would cover half the screen,
    // so there it's typed in once pressed.
    val tv = state.phone == Phone.TV
    var typing by remember { mutableStateOf(!tv) }
    LaunchedEffect(typing) { if (tv && typing) keyboard?.show() }
    val field = remember { MutableInteractionSource() }
    // Its buttons are inside it, where looking right of it for the next thing never finds them, so the remote is sent there and back.
    val fieldFocus = remember { FocusRequester() }
    // A song picked from the ones a name turned up, or none, the remote's back on the field, as after a link,
    // rather than wherever's next once the picker's gone.
    val picking = state.showsSongSearch
    var picked by remember { mutableStateOf(false) }
    LaunchedEffect(picking, busy) {
        if (picking) picked = true
        else if (picked && !busy && tv) {
            picked = false
            fieldFocus.requestFocus()
        }
    }
    val buttons = remember { FocusRequester() }
    // Keys reach it on their way to its buttons too, which it leaves to them.
    val onField = field.collectIsFocusedAsState().value
    // With no cursor in it, a ring says the remote is on it.
    val ringed = tv && !typing && onField
    TextField(
        value = state.linkText,
        onValueChange = actions.onUrlChange,
        singleLine = true,
        placeholder = { Text(stringResource(R.string.spotify_link_placeholder), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        // Offline, a link waits for the internet: the icon says so where links go in.
        leadingIcon = { if (state.offline) Offline() else AppIcon(R.drawable.ic_link, contentDescription = null) },
        trailingIcon = { LinkFieldTrailing(state, actions, busy, buttons) },
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Uri,
            imeAction = ImeAction.Go
        ),
        keyboardActions = KeyboardActions(onGo = { resolve() }),
        enabled = !busy,
        readOnly = !typing,
        interactionSource = field,
        shape = MaterialTheme.shapes.large,
        colors = pillTextFieldColors(),
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(fieldFocus)
            .then(if (ringed) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.large) else Modifier)
            .onFocusChanged { if (tv && !it.hasFocus) typing = false }
            .tvLinkFieldKeys(tv, onField, typing, focus, fieldFocus, buttons) { typing = true }
    )
    LinkConvertButton(state, busy, resolve)
}

@Composable
private fun LinkFieldTrailing(state: UiState, actions: ScreenActions, busy: Boolean, buttons: FocusRequester) {
    // Paste turns into clear as soon as there's text or a song open, and back.
    val bare = state.linkText.isEmpty() && state.result == null
    AnimatedContent(targetState = bare, transitionSpec = { swap() }, label = "trailing") { empty ->
        if (empty) {
            Row(Modifier.focusRequester(buttons).focusGroup()) {
                // Crosstune listens itself, or opens another app, which shares the song back here.
                actions.recognizer?.let { recognizer ->
                    IconButton(onClick = { actions.onRecognize(recognizer) }, enabled = !busy) {
                        // A song heard offline lights it up until it's named, once back online.
                        if (state.heardWaits) {
                            AppIcon(R.drawable.ic_recognize, contentDescription = stringResource(R.string.heard_waits), tint = MaterialTheme.colorScheme.primary)
                        } else {
                            AppIcon(R.drawable.ic_recognize, contentDescription = stringResource(R.string.recognize_button))
                        }
                    }
                }
                IconButton(onClick = actions.onPaste, enabled = !busy) {
                    AppIcon(R.drawable.ic_content_paste, contentDescription = stringResource(R.string.paste_button))
                }
            }
        } else {
            IconButton(onClick = actions.onClear, enabled = !busy, modifier = Modifier.focusRequester(buttons)) {
                AppIcon(R.drawable.ic_close, contentDescription = stringResource(R.string.clear_button))
            }
        }
    }
}

private fun Modifier.tvLinkFieldKeys(
    tv: Boolean,
    onField: Boolean,
    typing: Boolean,
    focus: FocusManager,
    fieldFocus: FocusRequester,
    buttons: FocusRequester,
    onStartTyping: () -> Unit
): Modifier = onPreviewKeyEvent { event ->
    when {
        !tv -> false
        // Up and down leave it, typing or not, as a single line has nowhere to go that way.
        event.key == Key.DirectionDown || event.key == Key.DirectionUp -> {
            if (event.type == KeyEventType.KeyDown) focus.moveFocus(if (event.key == Key.DirectionDown) FocusDirection.Down else FocusDirection.Up)
            true
        }
        !onField -> handleLinkButtonKey(event, focus, fieldFocus)
        else -> handleLinkFieldKey(event, typing, buttons, onStartTyping)
    }
}

private fun handleLinkButtonKey(event: KeyEvent, focus: FocusManager, fieldFocus: FocusRequester): Boolean {
    // On its buttons too it would take left and right as moving a cursor, so the remote goes from one to the next here,
    // and from the first back to it.
    if (event.key != Key.DirectionLeft && event.key != Key.DirectionRight) return false
    if (event.type == KeyEventType.KeyDown) {
        val direction = if (event.key == Key.DirectionLeft) FocusDirection.Left else FocusDirection.Right
        if (!focus.moveFocus(direction) && event.key == Key.DirectionLeft) fieldFocus.requestFocus()
    }
    return true
}

private fun handleLinkFieldKey(event: KeyEvent, typing: Boolean, buttons: FocusRequester, onStartTyping: () -> Unit): Boolean = when {
    typing -> false
    // Not typing, right goes to its buttons, rather than move a cursor that isn't there.
    event.key == Key.DirectionRight -> {
        if (event.type == KeyEventType.KeyDown) buttons.requestFocus()
        true
    }
    event.key in TV_SELECT_KEYS -> {
        if (event.type == KeyEventType.KeyUp) onStartTyping()
        true
    }
    else -> false
}

private val TV_SELECT_KEYS = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

@Composable
private fun LinkConvertButton(state: UiState, busy: Boolean, resolve: () -> Unit) {
    val convertModifier = Modifier
        .fillMaxWidth()
        .padding(top = 12.dp)
        .heightIn(min = 56.dp)
    val canConvert = !busy && state.linkText.isNotBlank()
    // A name, not a link, is searched for.
    val name = MusicLinks.parse(state.linkText) == null && !MusicLinks.looksLikeALink(state.linkText)
    val label = if (name) R.string.search_button else R.string.resolve_button
    val convertLabel = @Composable { Text(stringResource(label), style = MaterialTheme.typography.labelLarge) }
    // The text the result or error on screen came from: converting it again would change nothing,
    // and an error that's worth retrying has its own Try again.
    val shownText = rememberSaveable(state.resultCardKey, state.error) { state.linkText }
    val shown = (state.result != null || state.error != null) && state.linkText == shownText
    val press = rememberPress()
    // Only once there's something to convert: an empty field needs no button under it.
    AnimatedVisibility(visible = !shown && state.linkText.isNotBlank(), enter = Motion.appear, exit = Motion.disappear) {
        // The main action until there's a result; then the result's Open button is.
        if (state.result == null) {
            Button(onClick = resolve, enabled = canConvert, interactionSource = press.source, modifier = convertModifier.then(press.modifier)) { convertLabel() }
        } else {
            FilledTonalButton(onClick = resolve, enabled = canConvert, interactionSource = press.source, modifier = convertModifier.then(press.modifier)) { convertLabel() }
        }
    }
}

/**
 * The songs a typed name turned up, to pick from, since a song can be converted without its link.
 * The name searched for is on the sheet, so a list of songs says what it is a list of.
 */
@Composable
private fun SongSearchSheet(
    state: UiState,
    loadArtwork: suspend (String) -> ImageBitmap?,
    onPick: (MusicMetadata) -> Unit,
    onDismiss: () -> Unit,
    onPlaylist: () -> Unit = {}
) {
    ScreenAlert(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.song_search_title)) },
        text = {
            if (state.isSearchingSongs) {
                Waiting(stringResource(R.string.loading_text))
            } else {
                Column {
                    // ChatGPT's picks come in a moment later, ahead of the others.
                    if (state.isAskingForSongs) LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
                    // A mood, more than one song, makes a playlist of ChatGPT's picks.
                    if (state.songsFromChatGpt >= MainViewModel.MIN_PLAYLIST) {
                        FilledTonalButton(onClick = onPlaylist, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                            AppIcon(R.drawable.ic_queue_music, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(stringResource(R.string.song_search_playlist), modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                    // With a remote, the first song rather than Dismiss, which was all there was to focus while they were looked up, so OK picks it.
                    val first = remember { FocusRequester() }
                    val firstSong = state.songSearch.firstOrNull()
                    LaunchedEffect(firstSong) { if (firstSong != null) first.requestFocus() }
                    state.songSearch.forEachIndexed { index, song ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (index == 0) Modifier.focusRequester(first) else Modifier)
                                .clickable { onPick(song) }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CoverArt(song.artworkUrl, loadArtwork, size = 48.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                // Whole: versions like "(12 Mix)" are what tell songs of one name apart.
                                Text(song.title, style = MaterialTheme.typography.bodyLarge)
                                Text(song.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (index < state.songsFromChatGpt) {
                                AppIcon(R.drawable.ic_translator_chatgpt, contentDescription = stringResource(R.string.song_search_chatgpt), modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    // Offline, nothing found means nothing asked: the field's icon says so, and it's asked again once back.
                    if (state.songSearch.isEmpty() && !state.isAskingForSongs && !state.offline) {
                        Text(
                            stringResource(R.string.song_search_none, state.songSearchQuery),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss_button)) }
        }
    )
}

@Composable
private fun StatusSection(state: UiState, actions: ScreenActions) {
    AnimatedVisibility(visible = state.isLoading || state.isMatching, enter = Motion.appear, exit = Motion.disappear) {
        Waiting(stringResource(if (state.isLoading) R.string.loading_text else R.string.matching_text), Modifier.padding(top = 20.dp))
    }

    // Keyed on whether there's one, so a fixed error fades out with its message still on it.
    AnimatedContent(targetState = state.error, contentKey = { it != null }, transitionSpec = { fade() }, label = "error") { error ->
        if (error != null) ErrorCard(error, state, actions)
    }
}

@Composable
private fun ErrorCard(error: AppError, state: UiState, actions: ScreenActions) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp)
            // Links from other apps fail with nothing else changing on screen, so announce it.
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
            // One line: what went wrong, and trying again as an icon at its end.
            Row(modifier = Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                AppIcon(R.drawable.ic_error, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(
                    text = stringResource(error.messageRes),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)
                )
                if (state.canRetry) {
                    IconButton(onClick = actions.onRetry) {
                        AppIcon(R.drawable.ic_refresh, contentDescription = stringResource(R.string.retry_button))
                    }
                }
            }
            // The theme's accent color is hard to read on the error color.
            val onError = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer)
            // Only what else can be done, under it.
            val original = state.link?.service
            val others = if (error == AppError.RECOGNITION_UNAVAILABLE) actions.recognizers.filterNot { it.listensHere } else emptyList()
            if (error == AppError.MICROPHONE || others.isNotEmpty() || original != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(start = 20.dp)) {
                    if (error == AppError.MICROPHONE) {
                        TextButton(onClick = actions.onOpenMicrophoneSettings, colors = onError) {
                            Text(stringResource(R.string.open_settings_button))
                        }
                    }
                    // Shazam is busy, but another app may still name the song.
                    others.forEach { recognizer ->
                        TextButton(onClick = { actions.onRecognize(recognizer) }, colors = onError) {
                            Text(stringResource(R.string.open_app_button, recognizer.label))
                        }
                    }
                    // A link Crosstune couldn't read can still be opened in the app it belongs to.
                    original?.let { service ->
                        TextButton(onClick = actions.onOpenOriginal, colors = onError) {
                            Text(stringResource(service.openLabelRes))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ResultCard(result: MusicMetadata, state: UiState, actions: ScreenActions, onMainButtonShown: (Boolean) -> Unit = {}) {
    val destination = state.resultDestination
    val destinationReady = !state.isMatching && state.destinationUrl() != null
    // The cover lights the space behind it in its own color, which eases in once it's known.
    val glow by animateColorAsState(
        coverColor(result.artworkUrl, actions.loadArtwork) ?: MaterialTheme.colorScheme.primary,
        tween(durationMillis = 700),
        label = "glow"
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .animateContentSize(Motion.size)
            .testTag(RESULT_TAG),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        ResultArtwork(result.artworkUrl, state.link?.service, state.installed, glow, actions.loadArtwork)
        ResultTitleBlock(result, state.songsLike, actions.onCopySearch)
        ResultMissingBanner(
            visible = state.resultMissing && state.notFoundAction != NotFoundAction.SEARCH,
            destination = destination,
            installed = state.installed,
            canSearch = state.link?.service != null,
            onSearchResult = actions.onSearchResult
        )
        // The song, or a search for it, as Play right away puts first; with only one way in, that's all there is.
        val buttons = cardActions(result, state, actions)
        val focus = LocalScreenFocus.current
        // If the match removes the action the remote is on, hand the remote to the action that's left.
        val losesTool = state.phone == Phone.TV && focus != null &&
            listOf(OPEN_FOCUS, ARROW_FOCUS).drop(buttons.lastIndex).any(focus::isFocused)
        LaunchedEffect(buttons.size) {
            if (losesTool) focus.focusOn(MAIN_FOCUS)
        }
        RemoteBackAfterMatch(state, buttons, focus)
        // Only the width matters here. A change in the room left above the keyboard leaves the label alone.
        LineRoom(Modifier, Alignment.TopStart) {
            MainButton(buttons.first(), state, actions, onMainButtonShown)
        }
        QueueProgress(state.queueProgress)
        if (destination != state.defaultDestination) {
            TextButton(
                onClick = actions.onMakeDefault,
                modifier = Modifier.align(Alignment.CenterHorizontally),
                shape = RoundedCornerShape(24.dp)
            ) {
                SettingLabel(
                    stringResource(R.string.make_default_named, destination.label()),
                    style = MaterialTheme.typography.labelLarge.copy(textAlign = TextAlign.Center)
                )
            }
        }
        ResultToolsRow(result, state, destination, destinationReady, buttons, actions)
    }
}

@Composable
private fun ResultArtwork(
    artworkUrl: String?,
    service: MusicService?,
    installed: Set<MusicService>,
    glow: Color,
    loadArtwork: suspend (String) -> ImageBitmap?
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(296.dp)
            .background(Brush.radialGradient(listOf(glow.copy(alpha = 0.5f), Color.Transparent)))
    ) {
        Box {
            CoverArt(
                artworkUrl,
                loadArtwork,
                size = 208.dp,
                modifier = Modifier.shadow(28.dp, MaterialTheme.shapes.medium, ambientColor = glow, spotColor = glow)
            )
            // Where it's from, by its icon on the cover's corner rather than in words.
            service?.let { source ->
                val from = stringResource(R.string.from_service, stringResource(source.labelRes))
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 10.dp, y = 10.dp)
                        .shadow(6.dp, CircleShape)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(4.dp)
                        .semantics { contentDescription = from }
                ) {
                    DestinationIcon(Destination.Service(source), installed, size = 32.dp)
                }
            }
        }
    }
}

@Composable
private fun ResultTitleBlock(result: MusicMetadata, songsLike: Boolean, onCopySearch: () -> Unit) {
    // Tapping the song copies its search text, e.g. to paste into an app Crosstune can't open.
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .padding(top = 4.dp)
            .testTag(RESULT_TEXT_TAG)
            .clip(MaterialTheme.shapes.small)
            .clickable(interactionSource = null, indication = focusRing(MaterialTheme.shapes.small), onClickLabel = stringResource(R.string.copy_search_action), onClick = onCopySearch)
            // Inset inside the clip so the rounded corner doesn't cut into the first glyph.
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        // A song needs no saying; an album, playlist or artist does.
        if (result.type != ItemType.TRACK) {
            Text(
                text = stringResource(if (songsLike) R.string.songs_like_label else result.type.labelRes),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = 6.dp)
            )
        }
        // Whole, however long: the edit or version at the end is often what tells it apart.
        Text(
            text = result.title,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center
        )
        if (result.artist.isNotBlank()) {
            Text(
                text = result.artist,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}

@Composable
private fun ResultMissingBanner(
    visible: Boolean,
    destination: Destination,
    installed: Set<MusicService>,
    canSearch: Boolean,
    onSearchResult: () -> Unit
) {
    // It was looked for where it's going and isn't there, which is worth saying before the button.
    // Its app's icon, crossed out, says so at a glance, with a search there still a tap away, e.g. for another name.
    AnimatedVisibility(visible = visible, enter = Motion.appear, exit = Motion.disappear) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(28.dp)) {
                Box(Modifier.alpha(0.45f)) { DestinationIcon(destination, installed, size = 24.dp) }
                Box(
                    Modifier
                        .size(width = 34.dp, height = 2.5.dp)
                        .rotate(-45f)
                        .background(MaterialTheme.colorScheme.onSurface, CircleShape)
                )
            }
            Text(
                stringResource(R.string.not_found_on, destination.label()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 10.dp)
            )
            if (canSearch) {
                IconButton(onClick = onSearchResult, modifier = Modifier.padding(start = 4.dp)) {
                    AppIcon(R.drawable.ic_search, contentDescription = stringResource(R.string.search_anyway, destination.label()))
                }
            }
        }
    }
}

@Composable
private fun ResultToolsRow(
    result: MusicMetadata,
    state: UiState,
    destination: Destination,
    destinationReady: Boolean,
    buttons: List<MainAction>,
    actions: ScreenActions
) {
    // Flat: the song is the point, these are only within reach. Spread across the row, and onto
    // another where a big font or a long language leaves them no room, each word whole.
    FlowRow(modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag(CARD_TOOLS_TAG), horizontalArrangement = Arrangement.SpaceEvenly) {
        // With its songs listed, the songs are what's worth copying or sharing, e.g. to move
        // the list to another service, rather than a search for its name. The songs listed
        // right below say what's copied, so the label is short; screen readers hear it all.
        val songs = result.tracks.isNotEmpty()
        // Only a song has words, and one whose artist is unknown can't be looked up safely.
        val isSong = result.type == ItemType.TRACK && result.artist.isNotBlank()
        if (isSong) {
            ToolAction(R.drawable.ic_lyrics, stringResource(R.string.lyrics_button), actions.onShowLyrics)
        }
        if (state.canPlayAll) {
            ToolAction(
                R.drawable.ic_shuffle,
                stringResource(R.string.shuffle_button),
                actions.onShuffleAll,
                enabled = !state.isMatching && state.queueProgress == null,
                description = stringResource(R.string.shuffle_all_in, destination.label())
            )
        }
        // The other ways in, after the main button's: a search there, and the song opened without playing it.
        buttons.drop(1).forEachIndexed { index, action ->
            ToolAction(action.drawable, action.label, action.onClick, action.enabled, action.description, focus = if (index == 0) OPEN_FOCUS else ARROW_FOCUS)
        }
        ResultSecondaryTools(songs, isSong, result, state, destinationReady, actions)
    }
}

@Composable
private fun ResultSecondaryTools(
    songs: Boolean,
    isSong: Boolean,
    result: MusicMetadata,
    state: UiState,
    destinationReady: Boolean,
    actions: ScreenActions
) {
    val copy = Tool(
        R.drawable.ic_content_copy,
        stringResource(R.string.copy_button),
        stringResource(if (songs) R.string.copy_songs_button else R.string.copy_link_button),
        songs || destinationReady,
        onClick = if (songs) actions.onCopySongs else actions.onCopyLink
    )
    val share = Tool(
        R.drawable.ic_share,
        stringResource(R.string.share_button),
        stringResource(if (songs) R.string.share_songs_button else R.string.share_link_button),
        songs || destinationReady,
        onClick = if (songs) actions.onShareSongs else actions.onShareSearch
    )
    val keep = keepOffline(result, state, actions).takeIf { isSong || songs }
    // A list has few ways in, so all its tools fit the row. A song's rarer ones wait behind ⋮, said whole there,
    // but one with something to show, like a song kept, shows it in the row.
    // Once in the row, it stays while this card does: a song let go keeps its button where the finger, or the
    // remote, is on it, to keep it again.
    val stays = remember(OfflineSongs.idOf(result)) { BooleanArray(1) }
    stays[0] = stays[0] || keep?.shown == true
    val (inRow, behind) = listOfNotNull(copy, share, keep).partition { songs || it === keep && stays[0] }
    inRow.forEach { ToolAction(it.icon, it.label, it.onClick, it.enabled, it.description, it.alert) }
    if (!songs) MoreTools(behind)
}

/**
 * A tool under the song: its short [label] in the row, and all of what it does in [description], which a menu has room
 * for. [shown] while how it looks says something, so it can't wait out of sight; [alert] when that's something wrong.
 */
private class Tool(
    @DrawableRes val icon: Int,
    val label: String,
    val description: String,
    val enabled: Boolean = true,
    val shown: Boolean = false,
    val alert: Boolean = false,
    val onClick: () -> Unit
)

/**
 * The main way in, in a word, and where it opens at its end: one button, as the app is part of what it does. The app's
 * end opens the apps to pick from for just this result.
 */
@Composable
private fun MainButton(main: MainAction, state: UiState, actions: ScreenActions, onShown: (Boolean) -> Unit) {
    val press = rememberPress()
    val labelStyle = MaterialTheme.typography.labelLarge
    // The app picker, divider, padding, icon and gap used to leave 21 dp for "Play all" in a split screen.
    // When even the smallest label would be cut off, let it have the width under its icon.
    val widthOf = rememberTextWidth()
    val beside = with(LocalDensity.current) { lineRoom - (72.dp + 1.dp + 48.dp + 24.dp + ButtonDefaults.IconSpacing).roundToPx() }
    val compact = widthOf(main.label, labelStyle.copy(fontSize = 8.sp)) > beside
    // While it can't be pressed, the whole button is grey as any disabled one is. The app can still be picked.
    val ink = if (main.enabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    val fill = if (main.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val menuButton = remember { RemoteTarget() }
    var expanded by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .height(IntrinsicSize.Min)
            .then(press.modifier)
            .clip(if (compact) RoundedCornerShape(24.dp) else CircleShape)
            .background(fill)
            // Once it scrolls away, a floating copy of it takes over.
            .onGloballyPositioned { onShown(it.boundsInWindow().height > 0f) }
    ) {
        Surface(
            onClick = main.onClick,
            enabled = main.enabled,
            color = Color.Transparent,
            contentColor = ink.copy(alpha = if (main.enabled) 1f else 0.38f),
            interactionSource = press.source,
            modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = ICON_BUTTON).returnsFocus().semantics { role = Role.Button }
        ) {
            // The icon and word say what it does, the app at its end where; screen readers hear the app's name too.
            AnimatedContent(targetState = main, transitionSpec = { swap() }, contentKey = { Triple(it.icon, it.label, it.description) }, contentAlignment = Alignment.Center, label = "main") { shown ->
                val words = Modifier.clearAndSetSemantics { contentDescription = shown.description }
                if (compact) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = words.padding(8.dp)) {
                        MainIcon(shown, state.installed)
                        Spacer(Modifier.height(2.dp))
                        Text(shown.label, style = labelStyle, lineHeight = 1.3.em, textAlign = TextAlign.Center, autoSize = TitleSize(labelStyle))
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = words.padding(horizontal = 24.dp, vertical = 8.dp)
                    ) {
                        MainIcon(shown, state.installed)
                        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                        Text(
                            shown.label,
                            style = labelStyle,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = labelStyle.fontSize),
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                }
            }
        }
        Box(Modifier.width(1.dp).height(28.dp).background(ink.copy(alpha = 0.3f)))
        Box(Modifier.fillMaxHeight()) {
            // The app's icon has no name beside it here, so screen readers hear it, then what the arrow is for.
            val app = state.resultDestination.label()
            Surface(
                onClick = { expanded = true },
                color = Color.Transparent,
                contentColor = ink,
                modifier = Modifier.fillMaxHeight().remoteTarget(menuButton).testTag(DEFAULT_MENU_TAG).semantics {
                    contentDescription = app
                    role = Role.Button
                }
            ) {
                val inset = if (compact) Modifier.padding(horizontal = 8.dp) else Modifier.padding(start = 14.dp, end = 12.dp)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = inset) {
                    DestinationIcon(state.resultDestination, state.installed, size = 24.dp)
                    AppIcon(R.drawable.ic_expand_more, contentDescription = stringResource(R.string.choose_app_button), modifier = Modifier.padding(start = 4.dp).size(18.dp).flipWhen(expanded))
                }
            }
            ScreenMenu(menuButton, expanded = expanded, onDismissRequest = { expanded = false }) {
                DestinationChoices(state.destinations, state.installed, state.resultDestination) { destination ->
                    expanded = false
                    actions.onResultTargetChange(destination)
                }
            }
        }
    }
}

@Composable
@NonRestartableComposable
private fun MainIcon(shown: MainAction, installed: Set<MusicService>) {
    shown.icon?.let { DestinationIcon(it, installed, size = 24.dp) }
        ?: AppIcon(shown.drawable, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
}

/** The tools a song needs less often, behind ⋮: each said whole, with its icon. */
@Composable
private fun MoreTools(tools: List<Tool>) {
    val menuButton = remember { RemoteTarget() }
    var expanded by remember { mutableStateOf(false) }
    Box {
        Surface(
            onClick = { expanded = true },
            shape = MaterialTheme.shapes.medium,
            color = Color.Transparent,
            modifier = Modifier.remoteTarget(menuButton).returnsFocus(MORE_FOCUS).semantics { role = Role.Button }
        ) {
            // As wide as a tool with a word, its icon on their icons' line.
            Box(contentAlignment = Alignment.TopCenter, modifier = Modifier.widthIn(min = 72.dp).heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp)) {
                Icon(
                    painterResource(R.drawable.ic_more_vert),
                    contentDescription = stringResource(R.string.more_button),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
        ScreenMenu(menuButton, expanded = expanded, onDismissRequest = { expanded = false }) {
            tools.forEach { tool ->
                DropdownMenuItem(
                    text = { Text(tool.description) },
                    leadingIcon = {
                        Icon(painterResource(tool.icon), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                    },
                    enabled = tool.enabled,
                    onClick = {
                        expanded = false
                        tool.onClick()
                    }
                )
            }
        }
    }
}

/**
 * Keeps the song, album or playlist for offline, or lets it go. Its look says how that's going: kept,
 * still saving, with how many of its songs are, or out of the room it may take.
 */
@Composable
private fun keepOffline(result: MusicMetadata, state: UiState, actions: ScreenActions): Tool {
    val kept = state.keptOffline.firstOrNull { it.id == OfflineSongs.idOf(result) }
    val saved = kept?.songs?.count { OfflineSongs.keyOf(it) in kept.saved } ?: 0
    val full = kept != null && !kept.done && state.offlineUsedBytes >= state.offlineSpaceMb * MainViewModel.BYTES_PER_MB
    return Tool(
        if (kept?.done == true) R.drawable.ic_offline_pin else R.drawable.ic_download_for_offline,
        if (kept != null && !kept.done && kept.songs.size > 1) "$saved/${kept.songs.size}" else stringResource(R.string.keep_offline_label),
        stringResource(
            when {
                kept == null -> R.string.keep_offline
                kept.done -> R.string.kept_offline
                full -> R.string.offline_out_of_space
                else -> R.string.keeping_offline
            }
        ),
        shown = kept != null,
        alert = full,
        onClick = actions.onKeepOffline
    )
}

/** What a result's main button says and does. [description] adds the app's name, which its icon shows. */
private class MainAction(
    val label: String,
    val description: String,
    val enabled: Boolean,
    val icon: Destination? = null,
    @DrawableRes val drawable: Int = R.drawable.ic_open_in_new,
    val onClick: () -> Unit
)

/**
 * What a result's buttons say and do, the filled one first. A song its app plays from here plays, or else it opens, and a
 * search for it sits beside it, first when Play right away is off; one that plays can also just open, last. A playlist's
 * songs play, and with only one way in, such as a search where the song wasn't found as itself, that's the one button.
 */
@Composable
private fun cardActions(result: MusicMetadata, state: UiState, actions: ScreenActions): List<MainAction> {
    val destination = state.resultDestination
    val app = destination.label()
    val enabled = !state.isMatching && state.queueProgress == null
    if (state.isSongList) return listOf(playListedSongs(result, state, actions, app, enabled))
    // Not there, the song plays where it is instead, unless searching anyway was picked.
    state.link?.service?.takeIf { state.resultMissing && state.notFoundAction != NotFoundAction.SEARCH }?.let { original ->
        return listOf(MainAction(stringResource(R.string.open_button), stringResource(original.openLabelRes), enabled, Destination.Service(original), onClick = actions.onOpenOriginal))
    }
    val song = when {
        state.canPlayResult -> MainAction(
            stringResource(R.string.lyrics_play),
            stringResource(R.string.play_in_background, app),
            !state.playingResult && !state.isMatching,
            drawable = R.drawable.ic_play,
            onClick = actions.onPlayResult
        )
        state.destinationUrls[destination]?.exact == false -> null
        else -> MainAction(stringResource(R.string.open_button), destination.openLabel(), enabled, onClick = actions.onOpen)
    }
    val search = searchByNameOnCard(state, actions, app, hasSongAction = song != null)
    if (song == null) return listOf(search)
    // Where the song plays from here, it can also just open there, last, where it stays put.
    val open = MainAction(stringResource(R.string.open_button), destination.openLabel(), enabled, onClick = actions.onOpen).takeIf { state.opensApart }
    return (if (state.playRightAway) listOf(song, search) else listOf(search, song)) + listOfNotNull(open)
}

/**
 * A match can't be pressed while it runs, so it takes the remote off the card's button it was on, and Android puts it
 * anywhere, as on Settings: a song from Recent, whose card shows before its album answers, matches only then. Once the
 * match ends, the remote goes back to that button, or to the main one where that one went.
 */
@Composable
private fun RemoteBackAfterMatch(state: UiState, buttons: List<MainAction>, focus: ScreenFocus?) {
    // Read as the match starts, before the button it disables or removes lets the remote go.
    // A button the match leaves enabled keeps the remote itself.
    val onCard = focus?.takeIf { state.phone == Phone.TV }?.let { screen ->
        listOf(MAIN_FOCUS, OPEN_FOCUS, ARROW_FOCUS)
            .withIndex()
            .firstOrNull { (index, key) -> buttons.getOrNull(index)?.enabled != true && screen.isFocused(key) }
            ?.value
    }
    var back by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.isMatching) {
        if (state.isMatching) {
            back = onCard
            return@LaunchedEffect
        }
        // Each match sets it as it starts, so nothing else has to clear it.
        val key = back ?: return@LaunchedEffect
        if (focus?.focusOn(key) != true) focus?.focusOn(MAIN_FOCUS)
    }
}

/** A playlist's songs play, since a search for its name elsewhere rarely finds it. */
@Composable
private fun playListedSongs(result: MusicMetadata, state: UiState, actions: ScreenActions, app: String, enabled: Boolean): MainAction =
    if (state.canPlayAll) {
        MainAction(stringResource(R.string.play_all_button), stringResource(R.string.play_all_in, app), enabled, drawable = R.drawable.ic_play, onClick = actions.onPlayAll)
    } else {
        MainAction(stringResource(R.string.play_first_button), stringResource(R.string.play_first_in, app), enabled, drawable = R.drawable.ic_play) {
            actions.onOpenTrack(result.tracks.first())
        }
    }

/** A secondary Search doesn't need a match. Keep it available while the TV remote can be on it. */
@Composable
private fun searchByNameOnCard(state: UiState, actions: ScreenActions, app: String, hasSongAction: Boolean): MainAction {
    val holdsSearchFocus = state.phone == Phone.TV && state.playRightAway && hasSongAction
    return MainAction(
        stringResource(R.string.search_button),
        stringResource(R.string.search_in_destination, app),
        state.queueProgress == null && (!state.isMatching || holdsSearchFocus),
        drawable = R.drawable.ic_search,
        onClick = actions.onSearchResult
    )
}

/** The main button, floating at the bottom once the card it's on has scrolled away. */
@Composable
private fun PlayButton(result: MusicMetadata, state: UiState, actions: ScreenActions, visible: Boolean) {
    val main = cardActions(result, state, actions).first()
    val progress = state.queueProgress
    // While it can't be pressed it's grey as the card's own button is, but solid, as what scrolls under it shows through.
    val ink = if (main.enabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    val fill = if (main.enabled) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f).compositeOver(MaterialTheme.colorScheme.surface)
    }
    // While it finds the songs, it says how far it got.
    val text = progress?.let { stringResource(R.string.play_all_progress, it.first, it.second) } ?: main.label
    val said = if (progress == null) main.description else text
    AnimatedVisibility(visible = visible, enter = Motion.appear, exit = Motion.disappear) {
        ExtendedFloatingActionButton(
            onClick = { if (main.enabled) main.onClick() },
            containerColor = fill,
            contentColor = ink,
            // The button's word is hidden from screen readers by the button itself, so the button says what it does.
            modifier = Modifier.semantics {
                contentDescription = said
                if (!main.enabled) disabled()
            },
            icon = { DestinationIcon(state.resultDestination, state.installed, size = 24.dp) },
            text = { Text(text) }
        )
    }
}

/** Matching every song for Play all takes a moment, so it shows how far it got. */
@Composable
private fun QueueProgress(progress: Pair<Int, Int>?, modifier: Modifier = Modifier) {
    // The last count stays on while it fades out.
    var last by remember { mutableStateOf(0 to 1) }
    LaunchedEffect(progress) { progress?.let { last = it } }
    val shown = progress ?: last
    AnimatedVisibility(visible = progress != null, enter = Motion.appear, exit = Motion.disappear) {
        Waiting(stringResource(R.string.play_all_progress, shown.first, shown.second), modifier.padding(top = 16.dp)) { shown.first.toFloat() / shown.second }
    }
}

/** A bar with what's waited for said under it, and read out as it changes. [progress] is how far it got, when that's known. */
@Composable
private fun Waiting(text: String, modifier: Modifier = Modifier, progress: (() -> Float)? = null) {
    Column(modifier = modifier) {
        if (progress == null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(progress = progress, modifier = Modifier.fillMaxWidth())
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(top = 10.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
    }
}

/** A flat tool under the song: an icon over a short label, with no tile around it. */
@Composable
private fun ToolAction(
    icon: Int,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    /** What screen readers hear instead of a short [label]. */
    description: String? = null,
    /** In the error color, for something wrong with what it does. */
    alert: Boolean = false,
    /** Where the remote comes back to it. */
    focus: Any = label
) {
    val content = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f)
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        color = Color.Transparent,
        contentColor = content,
        modifier = Modifier.returnsFocus(focus)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .widthIn(min = 72.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .then(if (description != null) Modifier.clearAndSetSemantics { contentDescription = description } else Modifier)
        ) {
            Icon(
                painterResource(icon),
                contentDescription = null,
                tint = (if (alert) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary).copy(alpha = if (enabled) 1f else 0.38f),
                modifier = Modifier.size(22.dp)
            )
            // Long translations wrap to a second line instead of being cut off.
            Text(label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun HistorySection(history: List<HistoryEntry>, state: UiState, actions: ScreenActions) {
    val closed = LocalClosedSong.current
    var query by rememberSaveable { mutableStateOf("") }
    var searchExpanded by rememberSaveable { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val closeSearch = {
        searchExpanded = false
        query = ""
        keyboard?.hide()
        focus.clearFocus()
    }
    val closing = swipedAway(enabled = searchExpanded, onBack = closeSearch)
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 32.dp, bottom = 4.dp).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AnimatedContent(
            targetState = searchExpanded,
            modifier = Modifier.weight(1f),
            transitionSpec = {
                (fadeIn(Motion.fadeIn) + expandHorizontally(Motion.size, expandFrom = Alignment.End)) togetherWith fadeOut(Motion.fadeOut)
            },
            label = "recent search"
        ) { expanded ->
            if (expanded) {
                TextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.search_recent)) },
                    leadingIcon = { AppIcon(R.drawable.ic_search, contentDescription = null) },
                    shape = MaterialTheme.shapes.large,
                    colors = pillTextFieldColors(),
                    modifier = Modifier.fillMaxWidth().goingAway(closing, TransformOrigin(1f, 0.5f)).focusRequester(focusRequester)
                )
                LaunchedEffect(Unit) { focusRequester.requestFocus() }
            } else {
                // Beside its two buttons in a narrow window at a big font, smaller rather than broken inside the word (Issue #1528).
                SettingLabel(stringResource(R.string.history_title), style = MaterialTheme.typography.titleMedium.copy(color = MaterialTheme.colorScheme.onSurface))
            }
        }
        IconButton(onClick = { if (searchExpanded) closeSearch() else searchExpanded = true }) {
            AppIcon(
                if (searchExpanded) R.drawable.ic_close else R.drawable.ic_search,
                contentDescription = stringResource(if (searchExpanded) R.string.close_recent_search else R.string.search_recent)
            )
        }
        IconButton(onClick = actions.onClearHistory) {
            AppIcon(R.drawable.ic_delete, contentDescription = stringResource(R.string.clear_history_button))
        }
    }
    // Spaces in a row leave empty words between them, which every row has, so they need no taking out.
    val words = query.trim().lowercase().split(" ")
    val shown = history.filter { entry ->
        val text = "${entry.metadata.title} ${entry.metadata.artist}".lowercase()
        words.all { it in text }
    }
    Column(modifier = Modifier.animateContentSize(Motion.size), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        shown.forEachIndexed { index, entry ->
            // Keyed, so swiping one away doesn't hand its swipe to the row that moves up.
            key(entry.link.url) {
                // Only a row going somewhere other than the default app says where.
                // Two versions of a song, as a single and an album take, say how long each is, to tell them apart.
                val length = entry.metadata.lengthMs?.takeIf { history.any { other -> other !== entry && other.metadata.isNamedAs(entry.metadata) } }
                HistoryRow(
                    entry, state.ruleFor(entry.link)?.takeIf { it != state.defaultDestination }, state.installed, actions,
                    // Its height, not where it's drawn as it comes in.
                    (if (index == shown.lastIndex) Modifier.lastRow() else Modifier).enterIn(index), length,
                    closed?.takeIf { it.url == entry.link.url }?.focused
                )
            }
        }
    }
}

/**
 * One item in Recent: its cover, what it is, and a play button, which shows the app's icon instead
 * when it opens somewhere other than the default. Tapping the rest shows the full result; swiping
 * either way removes it.
 */
@Composable
private fun HistoryRow(
    entry: HistoryEntry,
    elsewhere: Destination?,
    installed: Set<MusicService>,
    actions: ScreenActions,
    modifier: Modifier = Modifier,
    lengthMs: Long? = null,
    takeFocus: (() -> Unit)? = null
) {
    val remove = stringResource(R.string.remove_button)
    SwipeToRemoveRow(
        onDismiss = { actions.onRemoveHistory(entry) },
        modifier = modifier
    ) {
        val focus = rememberRowButtonFocus()
        // Its song put away with Back, the remote comes back to it, once it's placed: a frame or a few later, as
        // Recent comes back.
        if (takeFocus != null) {
            LaunchedEffect(Unit) {
                focus.focusOncePlaced()
                takeFocus()
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .then(focus.rowModifier)
                .clickable(interactionSource = null, indication = focusRing(MaterialTheme.shapes.medium)) { actions.onHistoryEntryClick(entry) }
                // Swiping isn't something TalkBack can do, so removing is an action of its own there.
                .semantics { customActions = listOf(CustomAccessibilityAction(remove) { actions.onRemoveHistory(entry); true }) }
                .padding(start = 4.dp, end = 0.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CoverArt(entry.metadata.artworkUrl, actions.loadArtwork, size = 56.dp)
            Column(modifier = Modifier.padding(start = 16.dp, end = 8.dp).weight(1f)) {
                Text(
                    text = entry.metadata.title,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    // Most are songs, so only other kinds say what they are.
                    text = listOf(
                        if (entry.link.type == ItemType.TRACK) "" else stringResource(entry.link.type.labelRes),
                        entry.metadata.artist,
                        lengthMs?.let(::clockText).orEmpty()
                    )
                        .filter { it.isNotBlank() }
                        .joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            val press = rememberPress()
            val openLabel = stringResource(R.string.history_open, entry.metadata.title)
            IconButton(
                onClick = { actions.onHistoryOpen(entry) },
                interactionSource = press.source,
                modifier = press.modifier
                    .then(focus.buttonModifier)
                    .semantics { contentDescription = openLabel }
            ) {
                if (elsewhere != null) {
                    DestinationIcon(elsewhere, installed, size = 24.dp)
                } else {
                    AppIcon(R.drawable.ic_play, contentDescription = null, modifier = Modifier.size(28.dp))
                }
            }
        }
    }
}

/** What shows under a row as it's swiped: the error color, and a bin on the side it's going to. */
@Composable
internal fun RemoveBackground(direction: SwipeToDismissBoxValue) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.errorContainer)
            .padding(horizontal = 24.dp),
        contentAlignment = if (direction == SwipeToDismissBoxValue.StartToEnd) Alignment.CenterStart else Alignment.CenterEnd
    ) {
        AppIcon(R.drawable.ic_delete, contentDescription = null, modifier = Modifier.size(24.dp))
    }
}

/**
 * A collection's songs, each opening on its own where the result goes. A playlist's show their
 * covers; an album's, which share one, their number.
 */
@Composable
private fun PlaylistSongs(result: MusicMetadata, state: UiState, actions: ScreenActions) {
    val tracks = result.tracks
    val busy = state.queueProgress != null
    SectionHeader(
        title = stringResource(R.string.playlist_songs_title),
        modifier = Modifier.padding(top = 8.dp),
        action = when {
            // A playlist plays from the button above; an album opens as itself there.
            state.canPlayAll && !state.isSongList -> {
                {
                    TextButton(onClick = actions.onPlayAll, enabled = !busy) {
                        AppIcon(R.drawable.ic_play, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(stringResource(R.string.play_all_button), modifier = Modifier.padding(start = 6.dp))
                    }
                }
            }
            // Its service only shows the first ones without signing in.
            result.trackCount != null -> {
                {
                    Text(
                        stringResource(R.string.songs_shown, tracks.size, result.trackCount),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            else -> null
        }
    )
    val covers = result.type == ItemType.PLAYLIST
    Group {
        tracks.forEachIndexed { index, track ->
            val openLabel = stringResource(R.string.history_open, track.title)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClickLabel = openLabel) { actions.onOpenTrack(track) }
                    .padding(start = if (covers) 12.dp else 20.dp, end = 12.dp, top = if (covers) 8.dp else 10.dp, bottom = if (covers) 8.dp else 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (covers) {
                    CoverArt(track.artworkUrl, actions.loadArtwork, size = 44.dp)
                } else {
                    Text(
                        text = "${index + 1}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(min = 28.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f).padding(horizontal = if (covers) 12.dp else 8.dp)) {
                    Text(track.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (track.artist.isNotBlank()) {
                        Text(
                            track.artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                AppIcon(R.drawable.ic_play, contentDescription = null, modifier = Modifier.size(24.dp))
            }
        }
    }
}

/** Installed apps first: services whose app is installed, and frontend apps, which are only offered once installed. */
internal fun List<Destination>.installedFirst(installed: Set<MusicService>): List<Destination> =
    sortedBy { if (it.isInstalled(installed)) 0 else 1 }

private fun Destination.isInstalled(installed: Set<MusicService>) =
    (this as? Destination.Service)?.service in installed || (this is Destination.Alternative && packageName != null)

/**
 * What a menu of apps lists before More: the installed ones, the user's own sites, and [chosen];
 * null when that's all of them, or none of them is installed, which lists them all.
 */
internal fun List<Destination>.shortList(installed: Set<MusicService>, chosen: Destination?): List<Destination>? =
    installedFirst(installed).filter { it == chosen || it is Destination.Custom || it.isInstalled(installed) }
        .takeIf { short -> short.size < size && short.any { it.isInstalled(installed) } }

/** A menu of apps: the short list, then More for the rest, with a tick by [chosen]. Closed, it starts short again. */
@Composable
internal fun DestinationChoices(destinations: List<Destination>, installed: Set<MusicService>, chosen: Destination, onPick: (Destination) -> Unit) {
    var all by remember { mutableStateOf(false) }
    val short = destinations.shortList(installed, chosen).takeUnless { all }
    (short ?: destinations.installedFirst(installed)).forEach { destination ->
        PickedChoice(destination.label(), destination == chosen, onClick = { onPick(destination) }) { DestinationIcon(destination, installed) }
    }
    if (short != null) MoreChoice { all = true }
}

/** A menu's last item, which lists the apps left out. */
@Composable
private fun MoreChoice(onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(R.string.more_button)) },
        leadingIcon = { Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) { AppIcon(R.drawable.ic_expand_more, contentDescription = null) } },
        onClick = onClick
    )
}

/**
 * Text as big as [this], at any font: a letter that stands in for an icon is as big as the icons
 * beside it, which don't grow with the font, and stays inside the tile it's on.
 */
@Composable
internal fun Dp.asIconText(): TextUnit = with(LocalDensity.current) { toSp() }

/**
 * A destination's icon: an installed app's own, the bundled logo of a service, or, for sites
 * with no logo of their own (Invidious, Piped, custom ones), their first letter on a colored tile.
 */
@Composable
internal fun DestinationIcon(destination: Destination, installed: Set<MusicService>, size: Dp = 32.dp) {
    val context = LocalContext.current
    // A service's app may not be installed; a frontend app is only offered once it is.
    val app = destination.packageName?.takeIf { destination !is Destination.Service || destination.service in installed }
    val icon = remember(app) {
        app?.let { runCatching { context.packageManager.getApplicationIcon(it).toBitmap(96, 96).asImageBitmap() }.getOrNull() }
    }
    val tag = Modifier.testTag("destination-icon:" + destination.key)
    if (icon != null) {
        Image(icon, contentDescription = null, modifier = tag.size(size).clip(MaterialTheme.shapes.small))
        return
    }
    if (destination is Destination.Service) {
        Surface(modifier = Modifier.size(size), shape = MaterialTheme.shapes.small, color = Color.White) {
            Image(painterResource(destination.service.iconRes), contentDescription = null, modifier = tag.fillMaxSize().padding(size / 8))
        }
        return
    }
    val (letter, background) = when (destination) {
        is Destination.Alternative -> iconLetter(destination.frontend.label) to (destination.frontend.color?.let(::Color) ?: MaterialTheme.colorScheme.primary)
        else -> iconLetter(destination.label()) to MaterialTheme.colorScheme.tertiary
    }
    Surface(modifier = tag.size(size), shape = MaterialTheme.shapes.small, color = background, contentColor = Color.White) {
        Box(contentAlignment = Alignment.Center) {
            Text(letter, style = MaterialTheme.typography.titleMedium, fontSize = (size * 0.5f).asIconText(), lineHeight = (size * 0.5f).asIconText())
        }
    }
}

@Composable
private fun DestinationPicker(state: UiState, loadArtwork: suspend (String) -> ImageBitmap?, onPick: (Destination) -> Unit, onDismiss: () -> Unit) {
    ScreenAlert(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.picker_title)) },
        text = {
            Column {
                state.result?.let { result ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 16.dp)) {
                        CoverArt(result.artworkUrl, loadArtwork, size = 48.dp)
                        Column(modifier = Modifier.padding(start = 12.dp)) {
                            Text(result.title, style = MaterialTheme.typography.titleMedium)
                            Text(listOf(stringResource(result.type.labelRes), result.artist).filter { it.isNotBlank() }.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                val choices = state.destinations.filter { it !is Destination.Service || it.service != state.pickerHides }
                var all by rememberSaveable { mutableStateOf(false) }
                val short = choices.shortList(state.installed, null).takeUnless { all }
                (short ?: choices.installedFirst(state.installed)).forEach { destination ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onPick(destination) }.padding(vertical = 10.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        DestinationIcon(destination, state.installed)
                        Text(destination.openLabel(), style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (short != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { all = true }.padding(vertical = 10.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) { AppIcon(R.drawable.ic_expand_more, contentDescription = null) }
                        Text(stringResource(R.string.more_button), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel_button)) }
        }
    )
}

@Preview(showBackground = true)
@Composable
internal fun CrosstuneScreenPreview() {
    CrosstuneTheme {
        CrosstuneScreen(
            state = UiState(
                linkText = "https://open.spotify.com/track/11dFghVXANMlKmJXsNCbNl",
                result = MusicMetadata(
                    "Cut To The Feeling",
                    "Carly Rae Jepsen",
                    artworkUrl = "https://i.scdn.co/image/cut-to-the-feeling"
                ),
                link = MusicLink(
                    MusicService.SPOTIFY,
                    ItemType.TRACK,
                    "11dFghVXANMlKmJXsNCbNl",
                    "https://open.spotify.com/track/11dFghVXANMlKmJXsNCbNl"
                ),
                history = listOf(
                    HistoryEntry(
                        MusicLink(MusicService.DEEZER, ItemType.ALBUM, "137272602", "https://www.deezer.com/album/137272602"),
                        MusicMetadata("After Hours", "The Weeknd", ItemType.ALBUM)
                    )
                )
            ),
            actions = ScreenActions()
        )
    }
}

/**
 * A song from Recent or a playlist that the app it goes to doesn't have: where it is, by its own app,
 * leads, and a search there is still offered, e.g. for another name.
 */
@Composable
private fun NotFoundDialog(offer: NotFoundOffer, state: UiState, actions: ScreenActions) {
    val app = offer.destination.label()
    // Ticked, the way taken is the one taken from then on, without asking; Settings has it to change back.
    var remember by rememberSaveable { mutableStateOf(false) }
    ScreenAlert(
        onDismissRequest = actions.onDismissNotFoundOffer,
        icon = { DestinationIcon(offer.destination, state.installed) },
        title = { Text(offer.song.title) },
        text = {
            Column {
                Text(stringResource(R.string.not_found_on, app))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp)
                        .toggleable(remember, role = Role.Checkbox, onValueChange = { remember = it })
                ) {
                    Checkbox(checked = remember, onCheckedChange = null)
                    Text(stringResource(R.string.not_found_remember), modifier = Modifier.padding(start = 12.dp))
                }
            }
        },
        confirmButton = {
            offer.original?.service?.let { service ->
                TextButton(onClick = { actions.onTakeNotFoundOffer(true, remember) }) { Text(stringResource(service.openLabelRes)) }
            }
        },
        dismissButton = {
            TextButton(onClick = { actions.onTakeNotFoundOffer(false, remember) }) { Text(stringResource(R.string.search_anyway, app)) }
        }
    )
}

/** Practice, by its icon, with how many saved lines are due when any are. */
@Composable
private fun PracticeButton(due: Int, onClick: () -> Unit) {
    val label = stringResource(R.string.saved_practice)
    val description = if (due > 0) "$label, ${stringResource(R.string.practice_due, due)}" else label
    // Over the button, not in it: the button clips what's inside to its circle, cutting the count off.
    BadgedBox(
        badge = {
            // The count is in what the icon says, so it isn't said twice.
            if (due > 0) Badge(Modifier.offset(x = (-6).dp, y = 8.dp).testTag(PRACTICE_BADGE_TAG)) { Text(due.toString(), modifier = Modifier.clearAndSetSemantics { }) }
        }
    ) {
        IconButton(onClick = onClick, modifier = Modifier.returnsFocus(Screen.PRACTICE_LIST)) { AppIcon(R.drawable.ic_school, contentDescription = description) }
    }
}

/** A floating Play all needs this much room, and as much again for Undo, between the pinned bars. */
private val PlayButtonRoom = 72.dp

@Composable
private fun PlaylistEnd(list: MusicMetadata, state: UiState, actions: ScreenActions, floats: Boolean, visible: Boolean) {
    // Keep the same row height in both places. The top bar uses it to decide whether to scroll with the page.
    Box(Modifier.fillMaxWidth().height(PlayButtonRoom).lastRow(), contentAlignment = Alignment.Center) {
        if (!floats) PlayButton(list, state, actions, visible)
    }
}

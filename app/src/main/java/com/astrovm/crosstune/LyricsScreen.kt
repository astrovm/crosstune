package com.astrovm.crosstune

import android.icu.lang.UCharacter
import android.icu.lang.UCharacterCategory
import android.icu.lang.UProperty
import androidx.compose.ui.layout.Layout
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Constraints
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.border
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sign
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.draw.drawWithCache
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import android.view.accessibility.AccessibilityManager
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SingleChoiceSegmentedButtonRowScope
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.LocalTextStyle
import androidx.compose.foundation.text.TextAutoSize
import android.icu.text.BreakIterator
import androidx.compose.foundation.systemGestureExclusion
import android.os.SystemClock
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Button
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.Switch
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.platform.LocalConfiguration
import java.text.NumberFormat
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.material3.Typography
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import android.app.Activity
import android.util.LruCache
import android.view.WindowManager
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.animation.animateContentSize
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButton
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.Image
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator

internal const val LYRIC_LINE_TAG = "lyric-line"
internal const val LYRICS_SONG_TAG = "lyrics-song"
internal const val STUDY_LINE_TAG = "study-line"

/**
 * A song's words, filling the screen in the color of its cover. Timed words follow the song while
 * something says where it is, the line being sung lit and kept in view, and a line tapped moves the
 * music app there; otherwise they read as a page.
 */
@Composable
internal fun LyricsScreen(state: UiState, actions: ScreenActions) {
    val lyricsFor = state.lyricsFor ?: return
    // Named by the app playing it, a song often comes without a cover, which is then found for the result.
    val cover = lyricsFor.artworkUrl ?: state.lyricsPlaybackCover ?: state.result?.takeIf { SongNames.same(it.title, lyricsFor.title) && SongNames.sameArtist(it.artist, lyricsFor.artist) }?.artworkUrl
    val songWithCover = lyricsFor.copy(artworkUrl = cover)
    // A late cover must not close menus or restart timing for the same song (Issues #1485, #1490).
    val song = lyricsFor.identity
    // The line open to study, over the words.
    var studying by rememberSaveable(song) { mutableStateOf<Int?>(null) }
    // Which line it is, so it stays open on that line when lines before it go, e.g. a blank one, as another copy times the words.
    var studied by rememberSaveable(song) { mutableStateOf<Pair<String, Int>?>(null) }
    // The sheet about the whole song, open at what it means, its words to know, or its artist.
    var songTab by rememberSaveable(song) { mutableStateOf<SongTab?>(null) }
    // A problem with the words being reported.
    var reporting by rememberSaveable(song) { mutableStateOf(false) }
    val signedIn = state.chatGpt.email != null
    val openTab = { tab: SongTab ->
        songTab = tab
        // ChatGPT finds it all, so without it there's nothing to ask yet.
        if (signedIn && tab == SongTab.MEANING) actions.onExplainSong()
        if (signedIn && tab == SongTab.WORDS) actions.onFindWordsToKnow()
        if (signedIn && tab == SongTab.ARTIST) actions.onAboutArtist()
    }
    // Signed in from the sheet, what it's open at is asked for then.
    LaunchedEffect(signedIn) { if (signedIn) songTab?.let(openTab) }
    // Practice is drawn in the words' place, so what's below starts over once it closes; this, kept out here, sends a TV's
    // remote back to Study, which opened it, rather than to the bar's first button (Issue #1137). Saved, as on a TV's cover
    // the words are drawn afresh once Back closes it.
    var practised by rememberSaveable(song) { mutableStateOf(false) }
    if (state.practice != null) {
        SideEffect { practised = true }
        // Drawn in the words' place, it closes a line open to study for good, and the word looked up in it.
        LaunchedEffect(Unit) {
            studying = null
            actions.onDismissWord()
        }
        PracticeScreen(state, actions)
        return
    }
    // The song's lines to choose which to learn, open over the words; true when it's practised after.
    var choosing by rememberSaveable(song) { mutableStateOf<Boolean?>(null) }
    // Saved lines take the place of the words, so only the words hold the screen, and only while a song plays.
    KeepScreenOn(state.following?.clock?.playing == true)
    SwipedBack(onBack = actions.onDismissLyrics)
    // Where the words are scrolled to, kept out here so they're right where they were when they
    // come back, e.g. once the visuals come or go, with nothing to glide back to.
    val lyricList = rememberSaveable(song, saver = LazyListState.Saver) { LazyListState() }
    // Only the visuals, full screen, until a tap, Back or a swipe in from a side brings the words back.
    var visualsOnly by rememberSaveable { mutableStateOf(false) }
    // On a TV the remote starts on the bar, rather than walk every line to reach it, and Right from a line goes back there.
    val tv = state.phone == Phone.TV
    val remote = remember { RemoteOnBar(tv) }
    // The song's info and the bar get out of the way of the words a few seconds after the screen opens, or after the last touch or remote key.
    var touches by remember { mutableIntStateOf(0) }
    var awake by remember { mutableStateOf(true) }
    val showWords = {
        visualsOnly = false
        // The words come back with their tools, as after any touch or key: the one that brought them never reached the words, and
        // the tools' time may have run out under the visuals, which would leave a TV's remote nowhere to land.
        touches++
        remote.wordsBack()
    }
    // Putting the words in time: a line tapped is the one being sung. Only while something says where the song is.
    var timingPrompt by rememberSaveable(song) { mutableStateOf<TimingPrompt?>(null) }
    val player = state.following?.takeUnless { it.ad }
    val track = player?.takeIf { it.timingKnown }
    // Leave timing tools the user opened in place while the player is catching up.
    val timingTrack = if (timingPrompt == TimingPrompt.MANUAL) state.following else track
    val syncing = timingPrompt != null && timingTrack != null && state.lyricLines.isNotEmpty() && !state.lyricsTimedByEar
    // A music app can give us the title before the position. Offer timing when both are here.
    // A video's position can become usable because we just lined it up. In that case wait for
    // the result of the alignment to tell us if the words still need a correction.
    var offered by rememberSaveable(song) { mutableStateOf(false) }
    val offTake = state.lyricsOffTake
    LaunchedEffect(song, offTake, track != null || player?.video == true) {
        if (offTake && track != null && !offered) {
            offered = true
            if (timingPrompt == null) timingPrompt = TimingPrompt.AUTOMATIC
        }
    }
    val unsyncing = swipedAway(enabled = syncing) { timingPrompt = null }
    val onlyVisuals = visualsOnly && state.visuals
    // How far the words have come back, by Back, or by a swipe in from a side, which with Android's
    // bars hidden comes to the screen rather than as Back.
    val wordsBack = remember { Animatable(0f) }
    swipedAway(enabled = onlyVisuals, away = wordsBack, onBack = showWords)
    val tint by animateColorAsState(
        coverColor(cover, actions.loadArtwork) ?: MaterialTheme.colorScheme.primary,
        tween(durationMillis = 700),
        label = "lyrics tint"
    )
    // A menu or sheet opened from them gives the remote back to the tool that opened it as it's put away, so they're there to
    // take it, and stay as long as after a key: Back, which put it away, went to the menu or sheet, not to them.
    val wake = {
        awake = true
        touches += 1
    }
    // Counted from when they start to follow too, so playing doesn't hide them the moment it starts.
    LaunchedEffect(touches, state.following?.clock?.playing == true) {
        awake = true
        delay(TOOLS_SHOWN_MS)
        awake = false
    }
    var barMenu by remember(song) { mutableStateOf<BarMenu?>(null) }
    // Whether the remote is on the timing card.
    var onTiming by remember { mutableStateOf(false) }
    val bar = remember { RemoteTarget() }
    var modelOfferFocused by remember { mutableStateOf(false) }
    // What the song's info and its report open on a TV give the remote back to.
    val info = remote.requester(LyricsTool.INFO)
    val reportButton = remember { RemoteTarget() }
    // The line being sung, which the remote is handed to as the tools go, and the words, for when that line takes no key.
    val sungLine = remember { RemoteTarget() }
    val wordsList = remember { RemoteTarget() }
    // The line last open to study, which the remote goes back to as its card goes.
    var lastStudied by rememberSaveable(song) { mutableStateOf<Int?>(null) }
    val studiedLine = remember { RemoteTarget() }
    val shownLines = shownWordLines(state)
    val openLine = { line: Int ->
        studying = line
        studied = lineKeys(shownLines).getOrNull(line)
        lastStudied = line
    }
    // Where the line open to study is in the words shown now, following it when lines before it go.
    val studyingAt = studying?.let { lineNowAt(it, studied, shownLines) }
    // However the card goes, put away, its line gone from the words, or another song come, the screen hands the remote to the
    // first thing on it, Dismiss, which the next Select would press, so it goes back to that line; else to the line being sung,
    // or the words, where that line's gone or out of sight; else to the bar. A phone's keyboard too, where the card's window
    // gives it back to a line that may be gone; a finger leaves nothing to focus.
    val cardOpen = studyingAt != null && shownLines.getOrNull(studyingAt) != null
    // Whether a card has been open here, so the effect's first run, with none open yet, closes nothing.
    var cardOpened by remember { mutableStateOf(false) }
    val handBack = { if (!studiedLine.requestFocus() && !sungLine.requestFocus() && !wordsList.requestFocus()) bar.requestFocus() }
    LaunchedEffect(cardOpen) {
        if (cardOpen) cardOpened = true
        // A card kept while the screen was away, as under a fix step, whose line went meanwhile, is closed on the first run.
        if (cardOpen || !cardOpened && studying == null) return@LaunchedEffect
        // A line the words no longer have, as when they're written again shorter, closes for good, and the word looked up in it
        // goes with it. The screen left with the card open keeps it, with the card, for when it comes back; the app puts it away
        // once it starts the words afresh instead.
        studying = null
        actions.onDismissWord()
        handBack()
    }
    // They only go while timed words follow a song that's playing, where the words move on by themselves; paused, or read at
    // one's own pace, the tools stay. They also stay while there's something to do with them: a menu open, the words being put
    // in time, a sheet opened from them, which gives the remote back to the tool that opened it as it goes, or a screen reader
    // that can't tap to bring them back. The remote resting on them doesn't keep them, as on a TV it starts there; each key it
    // presses does.
    val following = state.following
    val gliding = state.lyricLines.isNotEmpty() && following != null && following.timingKnown && following.clock.playing
    val reader = rememberScreenReaderOn()
    // The song's report opens over its sheet, which can't close under it, so the sheet keeps the tools for it too.
    val sheetOpen = songTab != null || choosing != null
    val toolsShown = awake || !gliding || barMenu != null || sheetOpen || syncing || reader || modelOfferFocused
    if (state.singingModel == null && modelOfferFocused) SideEffect {
        // Keep the bar awake and put the remote back before it can act on another control.
        wake()
        remote.land(null)
        bar.requestFocus()
    }
    // Going, they hand the remote to the words, to the line being sung by name. Moved Up or Down from where it was, it could
    // land on Dismiss, which the next Select would press (Issue #1483). Coming back, by a key or by themselves as the song is
    // paused, they take it back to the tool it was on, rather than leave it on a line it never chose.
    val toTheWords = { if (!sungLine.requestFocus()) wordsList.requestFocus() }
    LaunchedEffect(toolsShown) {
        if (toolsShown) {
            remote.away?.let(remote::land)
            remote.away = null
        } else if (remote.onTool) {
            remote.away = remote.last
            toTheWords()
        }
    }
    // Put away with the remote on it, by Done, Back or a swipe, the timing card leaves the remote on Fix the timing, which opens
    // and closes it, whether that opened it or the card opened by itself, rather than on the tool the remote was last on. Gone by
    // itself as the tools go too, as when the words come to be timed by ear, it leaves it on the words, not on the fading bar, where
    // Android would hand it to Dismiss. Fix the timing goes then too, so there's no tool to come back to: a key brings the bar's first.
    LaunchedEffect(syncing) {
        if (syncing || !onTiming) return@LaunchedEffect
        if (toolsShown) remote.land(LyricsTool.SYNC) else toTheWords()
    }
    // The remote's key on the words, when the tools were away, only brings them back: the words took its focus as the tools
    // went, so it isn't aimed at a line. A tap is, so it does what a tap on that line does, and brings them back too.
    val toolsAway by rememberUpdatedState(!toolsShown)
    // The words arriving put their own tools first on the bar, so a remote no key has moved yet, which the screen put there,
    // goes to the first of them. One a key moved stays where it is, as the words come and go (Issue #1484).
    if (tv) LaunchedEffect(state.lyrics.isEmpty()) { if (remote.untouched) remote.land(null) }
    // Where the remote lands on the bar: Study back from Practice, which opened it, while the words show it; else the tool it's
    // sent back to, while that's there, or the bar's first.
    val landing = { remote.landOn(practised && state.lyrics.isNotEmpty(), toolsIn(state), bar) }
    // A line open to study puts the remote on its own first tool as its words are written again, so the bar leaves it there.
    val barTakesTheRemote = tv && toolsShown && studying == null
    WithVisuals(state, onlyVisuals, wordsBack, barMenu != null, onShowWords = showWords) { ground ->
    Surface(color = ground, contentColor = MaterialTheme.colorScheme.onSurface, modifier = Modifier.fillMaxSize()) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            // What the remote was on gone, e.g. Floating as the words go back to loading, Android hands it to the first thing on the
            // screen, Dismiss, which the next Select would press (Issue #1484). While the tools show, the bar takes it instead: the
            // tool it was last on, while that's there. The screen's own requests come in to what they ask for.
            .focusProperties {
                onEnter = {
                    if (barTakesTheRemote && requestedFocusDirection != FocusDirection.Enter) {
                        remote.goBack()
                        landing().requestFocus()
                    }
                }
            }
            .focusGroup()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        if (awaitPointerEvent(PointerEventPass.Initial).changes.any { it.changedToDown() }) touches++
                    }
                }
            }
            .onPreviewKeyEvent {
                if (tv && it.type == KeyEventType.KeyDown) {
                    touches++
                    // The words send the remote to Study each time until it's used: they do more than once as they come back.
                    practised = false
                    remote.untouched = false
                }
                false
            }
            .swipeLayers(downFromTop = true)
            // The cover's colour would only tint the visuals, so it shows without them.
            .then(
                if (state.visuals) Modifier
                else Modifier.background(Brush.verticalGradient(0f to tint.copy(alpha = 0.5f), 0.55f to tint.copy(alpha = 0.12f), 1f to ground))
            )
    ) {
        if (state.visuals) {
            // A little darker behind the phone's bar and the song, so they read over whatever the
            // visuals do; from the very top and edge to edge, so it has no edge of its own.
            val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(top + HEADER_SHADE)
                    .background(Brush.verticalGradient(0f to Color.Black.copy(alpha = state.visualsShade), 1f to Color.Transparent))
            )
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .align(Alignment.TopCenter)
                .widthIn(max = ContentMaxWidth)
        ) {
            // The song opens to what it's about, or, without ChatGPT, to the way to sign in for it.
            LyricsHeader(
                songWithCover, actions, state.canSkipNext, state.canSkipPrevious, toolsShown,
                onAbout = { openTab(SongTab.MEANING) }, onPlayer = actions.onLyricsToPlayer, about = Modifier.remoteOn(remote, LyricsTool.INFO),
                // Back from the player it opens on a TV, the remote comes back to it, where the words arriving then leave it.
                songFocus = Modifier.returnsFocus(LYRICS_SONG_TAG).onFocusChanged { if (it.isFocused) remote.untouched = false }
            )
            TranslationStatus(state.learning, state.offline, actions)
            ChordsStatus(state.chords, state.offline, actions)
            CapoStatus(state.chords)
            // The microphone turned down, e.g. to listen along, said here where it was asked for, with a way to allow it.
            ProblemRow(state.error == AppError.MICROPHONE, AppError.MICROPHONE.messageRes, R.string.open_settings_button to actions.onOpenMicrophoneSettings)
            // Timed words with no music app to say where the song is: on top, how they can follow one. Even
            // while they follow it by ear, as the microphone hears the room too, which may play another song.
            var followOffered by rememberSaveable { mutableStateOf(true) }
            AnimatedVisibility(visible = followOffered && state.lyricLines.isNotEmpty() && !state.canFollowApps) {
                FollowOffer(actions, fixing = state.fixingInOneTap == OneTapFix.FOLLOW, onDismiss = { followOffered = false })
            }
            AnimatedVisibility(visible = syncing, modifier = Modifier.goingAway(unsyncing, TransformOrigin(0.5f, 0f)).onFocusChanged { onTiming = it.hasFocus }) {
                SyncStrip(state.lyricsSynced, timingPrompt == TimingPrompt.AUTOMATIC, actions, onDone = { timingPrompt = null })
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    // The bar and its menus come and go over the words, so they never move for them.
                    .padding(bottom = 16.dp)
                    .onPreviewKeyEvent {
                        tv && it.type == KeyEventType.KeyDown && when {
                            toolsAway && it.key in SELECT_KEYS -> true
                            it.key != Key.DirectionRight -> false
                            toolsAway -> { remote.land(null); true }
                            else -> bar.requestFocus()
                        }
                    }
            ) {
                // Each state swaps in for the last, so the words arrive rather than appear.
                AnimatedContent(targetState = lyricsShown(state), transitionSpec = { fade() }, label = "lyrics") { shown ->
                    if (shown == LyricsShown.LOADING) {
                        val loading = stringResource(R.string.lyrics_loading)
                        LyricsMessage(Modifier.semantics { contentDescription = loading }) { LoadingLines() }
                    } else if (shown == LyricsShown.FAILED) {
                        LyricsMessage {
                            // Offline, they're looked up again as soon as the internet is back, so there's nothing to tap.
                            if (state.offline) {
                                Offline(Modifier.size(72.dp), iconSize = 36.dp)
                            } else {
                                FilledTonalIconButton(onClick = actions.onShowLyrics, modifier = Modifier.size(72.dp)) {
                                    Icon(painterResource(R.drawable.ic_refresh), contentDescription = stringResource(R.string.retry_button), modifier = Modifier.size(36.dp))
                                }
                            }
                        }
                    } else if (shown == LyricsShown.NONE) {
                        LyricsMessage {
                            Icon(
                                painterResource(R.drawable.ic_music_note),
                                contentDescription = stringResource(if (state.lyricsInstrumental) R.string.lyrics_instrumental else R.string.lyrics_none),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                modifier = Modifier.size(72.dp)
                            )
                        }
                    } else if (shown == LyricsShown.LINES) {
                        LyricLines(state, actions, lyricList, syncing, onStudy = openLine, sungLine = sungLine, words = wordsList, studied = lastStudied, studiedLine = studiedLine, onLeftBehind = toTheWords)
                    } else {
                        PlainLyrics(state.lyrics, state.learning.wordsScale, state.wordsCentered)
                    }
                }
            }
        }
        // A touch on the words, or anywhere else outside the card, puts the menu away. A tap and a
        // hold both do. The card and the bar are drawn over this, so they still take their own touches.
        if (barMenu != null) {
            Box(
                Modifier
                    .fillMaxSize()
                    .testTag("lyrics-menu-scrim")
                    .pointerInput(barMenu) {
                        detectTapGestures(
                            onTap = { barMenu = null },
                            onLongPress = { barMenu = null },
                        )
                    }
            )
        }
        LyricsActions(
            state, actions, toolsShown, syncing, onOnlyVisuals = { visualsOnly = true },
            onSync = { timingPrompt = if (syncing) null else TimingPrompt.MANUAL },
            onChooseLines = { practise -> choosing = practise },
            menu = barMenu,
            onMenuChange = {
                if (it == null) wake()
                barMenu = it
            },
            bar = bar, remote = remote, landOn = landing,
            onModelOfferFocus = { modelOfferFocused = tv && it },
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
        )
    }
    }
    }
    songTab?.let { tab ->
        SongSheet(
            state, actions, tab, onTab = openTab, onReport = { reporting = true }, onSongsLike = { actions.onSongsLike(lyricsFor) },
            onDismiss = {
                songTab = null
                wake()
            },
            opener = info, reportButton = reportButton
        )
    }
    if (reporting) {
        SongReportDialog(state.report, onSend = actions.onSendReport, opener = reportButton, onDismiss = {
            reporting = false
            wake()
            actions.onCloseReport()
        })
    }
    // Opened from the Study menu, it gives the remote back to Study.
    choosing?.let { practise ->
        ChooseLinesSheet(songWithCover, state, actions, practise, opener = remote.requester(LyricsTool.STUDY)) {
            choosing = null
            wake()
        }
    }
    if (studyingAt != null) {
        val key = lineKeys(shownLines).getOrNull(studyingAt)
        // Stay on this line if it is rewritten in place (e.g. romaji -> own script) or moves again later.
        if (key != null && (studying != studyingAt || studied != key)) {
            SideEffect {
                studying = studyingAt
                studied = key
                lastStudied = studyingAt
            }
        }
        LineSheet(studyingAt, state, actions) { studying = null }
    }
}

/**
 * The words over MilkDrop visuals when they're on, always in the dark so they read over them, on
 * no ground of their own, the visuals darkened instead; otherwise on the usual one. With [only], the visuals
 * alone fill the screen, the phone's bars too, until a tap [onShowWords]. The visuals stay as they
 * are either way, so the words coming and going don't start them over.
 */
@Composable
private fun WithVisuals(state: UiState, only: Boolean, wordsBack: Animatable<Float, AnimationVector1D>, menuOpen: Boolean, onShowWords: () -> Unit, content: @Composable (ground: Color) -> Unit) {
    if (!state.visuals) return content(MaterialTheme.colorScheme.surface)
    CrosstuneTheme(darkTheme = true, palette = state.palette, pureBlack = true) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Keep a reading scrim even at the lightest setting. Menus soften the moving background further.
            val readingShade = if (menuOpen) 0.75f else 0.5f
            // Darkened as they're drawn, smaller than the screen, rather than under a shade over the whole of it.
            val reading = readingShade + (1f - readingShade) * state.visualsShade
            // Swiped back to, the words and their shade come as far as the swipe has.
            val coming = if (only) wordsBack.value else 1f
            val ceiling = 1f - (1f - VISUALS_CEILING) * coming
            LocalVisuals.current(state.visualsPlay.copy(shade = reading * coming, ceiling = ceiling, behind = true), Modifier.fillMaxSize())
            if (only) {
                HiddenSystemBars()
                if (coming > 0f) Box(Modifier.graphicsLayer { alpha = coming }) { content(Color.Transparent) }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .swipedInFromSides(wordsBack, onShowWords)
                        .clickable(interactionSource = null, indication = null, onClickLabel = stringResource(R.string.visuals_show_words), onClick = onShowWords)
                )
            } else {
                content(Color.Transparent)
            }
        }
    }
}

/**
 * Whether a screen reader is on, which takes a tap to read what's under it rather than bring back what's gone. Any other
 * accessibility service, e.g. a password manager's, leaves taps as they are, so it doesn't count.
 */
@Composable
private fun rememberScreenReaderOn(): Boolean {
    val manager = LocalContext.current.getSystemService(AccessibilityManager::class.java)
    var on by remember { mutableStateOf(manager.isTouchExplorationEnabled) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager.addTouchExplorationStateChangeListener(listener)
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}

/**
 * Holds the screen awake while the words follow a song that's playing. The phone's own timer
 * takes over once the song pauses, nothing says where it is, or these words leave the screen.
 */
@Composable
private fun KeepScreenOn(playing: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, playing) {
        val window = (view.context as? Activity)?.window ?: return@DisposableEffect onDispose {}
        if (playing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}

/** The phone's status and navigation bars out of the way while this shows; a swipe from an edge brings them back for a moment. */
@Composable
private fun HiddenSystemBars() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.context as? Activity)?.window ?: return@DisposableEffect onDispose {}
        val bars = WindowCompat.getInsetsController(window, view)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { bars.show(WindowInsetsCompat.Type.systemBars()) }
    }
}


private enum class LyricsShown { LOADING, FAILED, NONE, LINES, PLAIN }

private fun lyricsShown(state: UiState): LyricsShown = when {
    state.isLoadingLyrics -> LyricsShown.LOADING
    state.lyricsFailed -> LyricsShown.FAILED
    state.lyrics.isEmpty() -> LyricsShown.NONE
    // Keep the same list and its focused row as a translation or a chord sheet gains timing.
    state.lyricLines.isNotEmpty() || state.learning.shows || (state.chords.on && state.chords.sheet != null) -> LyricsShown.LINES
    else -> LyricsShown.PLAIN
}

/**
 * The song the words are of, and the way back. Swiped sideways, as in a music app's own player, the
 * app playing it goes on to its next song, or back to the one before, while it can.
 */
@Composable
private fun LyricsHeader(
    song: MusicMetadata,
    actions: ScreenActions,
    canSkipNext: Boolean,
    canSkipPrevious: Boolean,
    /** Whether the song's info button shows, rather than leaving the song's name and cover alone. */
    showAbout: Boolean,
    onAbout: () -> Unit,
    /** A tap on the song, which goes down to its player, as a swipe down does. */
    onPlayer: () -> Unit,
    /** The info button's place, which a TV's remote is sent back to by name. */
    about: Modifier,
    /** The song's place, which a TV's remote comes back to. */
    songFocus: Modifier
) {
    // How far the song is swiped; the next one comes in from the side it went out to.
    val swiped = remember { Animatable(0f) }
    var skippedNext by remember { mutableStateOf<Boolean?>(null) }
    // Once the song has changed it's back in place, for the new one, which came in the way it was skipped.
    LaunchedEffect(song.title, song.artist) {
        swiped.snapTo(0f)
        skippedNext = null
    }
    val scope = rememberCoroutineScope()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val canNext by rememberUpdatedState(canSkipNext)
    val canPrevious by rememberUpdatedState(canSkipPrevious)
    val onSkip by rememberUpdatedState(actions.onSkipSong)
    val nextSong = stringResource(R.string.lyrics_next_song)
    val previousSong = stringResource(R.string.lyrics_previous_song)
    val skip = { next: Boolean ->
        skippedNext = next
        onSkip(next)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)
    ) {
        IconButton(onClick = actions.onDismissLyrics) {
            AppIcon(R.drawable.ic_expand_more, contentDescription = stringResource(R.string.dismiss_button))
        }
        // The next song heard swaps in for the last.
        val aboutLabel = stringResource(R.string.lyrics_about_song)
        AnimatedContent(
            targetState = song,
            transitionSpec = { skippedNext?.let { slide(forward = it) } ?: swap() },
            label = "lyrics song",
            modifier = Modifier.weight(1f)
                .testTag(LYRICS_SONG_TAG)
                .then(songFocus)
                .semantics {
                    val skips = listOfNotNull(
                        CustomAccessibilityAction(previousSong) { skip(false); true }.takeIf { canSkipPrevious },
                        CustomAccessibilityAction(nextSong) { skip(true); true }.takeIf { canSkipNext }
                    )
                    if (skips.isNotEmpty()) customActions = skips
                }
                // The touch area stays put while the song moves, so a short swipe isn't a tap on it.
                .clickable(onClickLabel = stringResource(R.string.lyrics_to_player), onClick = onPlayer)
                .pointerInput(rtl) {
                    // Toward the start of the line, as reading goes, is on to the next song.
                    fun next(offset: Float) = (offset < 0f) != rtl
                    fun can(offset: Float) = if (next(offset)) canNext else canPrevious
                    // How far this swipe went, from wherever the song was, e.g. still on its way out from the last one.
                    var dragged = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { dragged = 0f },
                        onDragEnd = {
                            val far = dragged
                            scope.launch {
                                if (abs(far) > size.width * SKIP_SWIPE_FRACTION && can(far)) {
                                    skip(next(far))
                                    swiped.animateTo(sign(far) * size.width, tween(SKIP_OUT_MS))
                                    // Still this song a while on, e.g. back to its own start, it comes back.
                                    delay(SKIP_WAIT_MS)
                                }
                                swiped.animateTo(0f, spring())
                            }
                        },
                        onDragCancel = { scope.launch { swiped.animateTo(0f, spring()) } }
                    ) { change, amount ->
                        if (!canNext && !canPrevious) return@detectHorizontalDragGestures
                        change.consume()
                        dragged += amount
                        // With nowhere to go that way, it gives a little and springs back.
                        val moved = if (can(dragged)) amount else amount / SKIP_RESISTANCE
                        scope.launch { swiped.snapTo(swiped.value + moved) }
                    }
                }
                .clip(MaterialTheme.shapes.medium)
                .graphicsLayer {
                    translationX = swiped.value
                    alpha = 1f - (abs(swiped.value) / size.width).coerceIn(0f, 1f)
                }
        ) { shown ->
            HeaderSong(shown, actions.loadArtwork)
        }
        AboutButton(showAbout, aboutLabel, onAbout, about)
    }
}

/** The song in the header: its cover, its title and its artist. */
@Composable
internal fun HeaderSong(shown: MusicMetadata, loadArtwork: suspend (String) -> ImageBitmap?) {
    val style = MaterialTheme.typography.titleMedium
    val measurer = rememberTextMeasurer()
    BoxWithConstraints {
        // In a window as narrow as a split screen gives, at the largest font, the cover could leave the title only its "…"
        // (Issue #1404). The title is what says which song it is, so it takes the cover's room unless it shows its start beside it;
        // the cover's colour still tints the screen.
        val room = (constraints.maxWidth - with(LocalDensity.current) { COVER_ROOM.roundToPx() }).coerceAtLeast(0)
        val cover = remember(shown.title, style, room, measurer) {
            measurer.measure(shown.title, style, TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = room)).showsStart()
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
            if (cover) CoverArt(shown.artworkUrl, loadArtwork, size = 48.dp, modifier = Modifier.padding(start = 4.dp))
            Column(modifier = Modifier.padding(start = if (cover) 14.dp else 4.dp)) {
                Text(shown.title, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    shown.artist,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/** What the header's cover takes of the song's room: its margin, itself and the gap to the title. */
private val COVER_ROOM = 4.dp + 48.dp + 14.dp

/**
 * Whether a one-line text shows at least its first letter, as the reader sees one: whole, or cut after something to read with
 * "…". A cut line shows up to where its "…" starts, which Android puts between letters, never inside one, and at the line's start
 * when only "…" shows.
 */
internal fun TextLayoutResult.showsStart(): Boolean =
    !isLineEllipsized(0) || layoutInput.text.text.take(getLineEnd(0, visibleEnd = true)).readable()

/**
 * Whether [this] has something to read: a letter, digit, symbol, emoji or punctuation. A combining mark with no letter to sit on, a
 * space, or a format or control character is nothing to read on its own (Issue #1491). By the phone's own ICU, as Android lays text
 * out by it.
 */
internal fun CharSequence.readable(): Boolean = codePoints().anyMatch { UCharacter.getType(it) !in UNREADABLE }

private val UNREADABLE = listOf(
    UCharacterCategory.NON_SPACING_MARK,
    UCharacterCategory.ENCLOSING_MARK,
    UCharacterCategory.COMBINING_SPACING_MARK,
    UCharacterCategory.SPACE_SEPARATOR,
    UCharacterCategory.LINE_SEPARATOR,
    UCharacterCategory.PARAGRAPH_SEPARATOR,
    UCharacterCategory.FORMAT,
    UCharacterCategory.CONTROL
).map(Byte::toInt).toSet()

/** The song's info button. It fades out of its place rather than leave it, so the song doesn't move. */
@Composable
private fun AboutButton(shown: Boolean, label: String, onClick: () -> Unit, modifier: Modifier) {
    Box(modifier = modifier.size(48.dp)) {
        AnimatedVisibility(visible = shown, enter = fadeIn(tween(TOOLS_FADE_MS)), exit = fadeOut(tween(TOOLS_FADE_MS))) {
            IconButton(onClick = onClick) { AppIcon(R.drawable.ic_info, contentDescription = label) }
        }
    }
}

/**
 * What can be done with the words, in a bar at the bottom, where a thumb reaches: what helps read
 * them, the visuals, floating them, and what they follow. The bar and what opens over it go while
 * the words glide, unless [shown]; the offer to report problems stays, in the bar's place, until it's answered.
 */
@Composable
private fun LyricsActions(
    state: UiState,
    actions: ScreenActions,
    shown: Boolean,
    syncing: Boolean,
    onOnlyVisuals: () -> Unit,
    onSync: () -> Unit,
    /** Opens the song's lines to choose from, to practise after when true. */
    onChooseLines: (Boolean) -> Unit,
    menu: BarMenu?,
    onMenuChange: (BarMenu?) -> Unit,
    /** The bar, for a TV remote, which lands on its first tool. */
    bar: RemoteTarget,
    /** Where a TV's remote goes on the bar, and each tool by name. */
    remote: RemoteOnBar,
    /**
     * Where the remote lands when it's sent to the bar: the tool it's sent back to, [bar], or Study back from Practice. Asked as
     * it lands, as it can be sent there after the screen was last drawn.
     */
    landOn: () -> RemoteTarget,
    onModelOfferFocus: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val ends = remember { MenuEnds() }
    var menuFocused by remember { mutableStateOf(false) }
    // A menu put away with the remote in it gives focus back to the button that opened it, even if a click opened it without focusing it.
    val close = {
        if (menuFocused) menu?.let { remote.requester(it.tool).requestFocus() }
        onMenuChange(null)
    }
    // The readings page handles back first, while it's open, and returns to its card.
    val closing = swipedAway(enabled = menu != null, shown = menu, onBack = close)
    // The bar's place stays when it goes, so the offer over it doesn't move for it.
    var barHeight by remember { mutableIntStateOf(0) }
    var offerFocused by remember { mutableStateOf(false) }
    // Where the bar is scrolled to, kept while it fades away and back, so the tool scrolled to is still there; a new song starts at the bar's start.
    val barScroll = remember(state.lyricsFor?.identity) { ScrollState(0) }
    Box(modifier = modifier.widthIn(max = 392.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            // In a short window the upper panels may scroll, but the bar still needs room for its tools.
            AnimatedVisibility(visible = shown, modifier = Modifier.weight(1f, fill = false), enter = fadeIn(tween(TOOLS_FADE_MS)), exit = fadeOut(tween(TOOLS_FADE_MS))) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    // Swiped back, a menu sinks into its bar. Leave room for the offer below it.
                    Column(Modifier.weight(1f, fill = false).goingAway(closing, TransformOrigin(0.5f, 1f)).onFocusChanged { menuFocused = it.hasFocus }) {
                        LearnMenu(menu == BarMenu.LEARN && state.lyrics.isNotEmpty(), state, actions, ends.last)
                        StudyMenu(menu == BarMenu.STUDY && state.lyrics.isNotEmpty(), state, actions, onChooseLines, close, ends.last)
                        // Off, the visuals take the screen drawn over them with them, so the remote is sent back to their button.
                        VisualsMenu(menu == BarMenu.VISUALS && state.visuals, state, actions, onOnlyVisuals, close, onHide = { remote.land(LyricsTool.VISUALS) }, last = ends.last)
                    }
                    state.singingModel?.let {
                        SingingModelOffer(it, actions, ends.offer, ends.fromOffer(menu), tv = state.phone == Phone.TV, onFocus = onModelOfferFocus)
                    }
                }
            }
            // Not while a menu is open, which it would push up under a finger.
            if (state.reportOffer && menu == null) {
                ReportOffer(
                    state.reportOfferFor, actions,
                    // Answered with the remote on it, the remote goes back to the bar rather than nowhere.
                    onAnswered = { if (offerFocused) remote.land(null) },
                    modifier = Modifier.onFocusChanged { offerFocused = it.hasFocus }
                )
            }
            val place = with(LocalDensity.current) { barHeight.toDp() }
            Column(Modifier.heightIn(min = place)) {
                AnimatedVisibility(visible = shown, enter = fadeIn(tween(TOOLS_FADE_MS)), exit = fadeOut(tween(TOOLS_FADE_MS))) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
                        shape = CircleShape,
                        shadowElevation = 6.dp,
                        modifier = Modifier.onSizeChanged { barHeight = maxOf(barHeight, it.height) }
                    ) {
                        BarTools(state, actions, syncing, menu, onMenuChange, onSync, bar, remote, landOn, barScroll, ends)
                    }
                }
            }
        }
    }
}

private enum class BarMenu(val tool: LyricsTool) { LEARN(LyricsTool.LEARN), STUDY(LyricsTool.STUDY), VISUALS(LyricsTool.VISUALS) }

/** What a TV's remote can be on among the tools that come and go with the bar: the bar's own and the song's info. */
private enum class LyricsTool { INFO, LEARN, STUDY, VISUALS, FLOAT, SYNC, SOURCE, PLAY }

/** The tools [state] shows, which the remote can be sent back to. */
private fun toolsIn(state: UiState): Set<LyricsTool> = buildSet {
    add(LyricsTool.INFO)
    add(LyricsTool.VISUALS)
    add(LyricsTool.SOURCE)
    // The song's lines are learned, and lines kept are studied.
    if (state.lyrics.isNotEmpty()) addAll(listOf(LyricsTool.LEARN, LyricsTool.STUDY))
    // Floating shows the line being sung, which only timed words have.
    if (state.lyricLines.isNotEmpty()) add(LyricsTool.FLOAT)
    // Putting the words in time needs to know where the song is, and words timed by ear time themselves.
    if (state.lyricLines.isNotEmpty() && state.following != null && !state.lyricsTimedByEar) add(LyricsTool.SYNC)
    if (playFrom(state) != null) add(LyricsTool.PLAY)
}

/** Not playing anywhere yet, the song's app, which starts it from the bar. */
private fun playFrom(state: UiState) = (state.resultDestination as? Destination.Service)?.takeIf { state.canPlayFromLyrics }

/**
 * Where a TV's remote goes as the tools come and go, and as what they show changes: whether it's to land on the bar once the
 * bar is there to take it ([focusBar]), and on which tool. Each tool is asked for by name, as the one the remote was on is a
 * new one each time the bar comes back, grows, or is drawn afresh, as it is when the visuals go off or on.
 */
private class RemoteOnBar(private val tv: Boolean) {
    /** Whether the remote is to land on the bar once it's there to take it; a TV's starts there, rather than walk every line to reach it. */
    var focusBar by mutableStateOf(tv)

    /** Whether no key has moved the remote since the screen put it on the bar. */
    var untouched = tv

    /** The tool the remote went to the words from, as the tools went, which the next key takes it back to. */
    var away: LyricsTool? = null

    /** The tool the remote is on, or was on last. */
    var last: LyricsTool? = null
        private set

    /** Whether the remote is on one of the tools. */
    var onTool = false
        private set

    /** The tool the remote is to land on, or null for the bar's first. */
    private var to: LyricsTool? = null

    private val requesters = LyricsTool.entries.associateWith { RemoteTarget() }

    fun requester(tool: LyricsTool) = requesters.getValue(tool)

    fun focused(tool: LyricsTool, focused: Boolean) {
        if (focused) {
            last = tool
            onTool = true
        } else if (last == tool) {
            onTool = false
        }
    }

    /** Sends the remote to [tool], or with null to the bar's first tool, once the bar is there. */
    fun land(tool: LyricsTool?) {
        to = tool
        focusBar = true
    }

    /** The words back from the visuals alone give the remote to the bar's visuals button, which sent it away, rather than to nowhere. */
    fun wordsBack() {
        if (tv) land(LyricsTool.VISUALS)
    }

    /** Sends the remote back to the tool it was last on, unless it's already being sent somewhere. */
    fun goBack() {
        if (!focusBar) land(last)
    }

    /** Study back from Practice, which opened it; else the tool it's sent to, while it's there; else the bar's first tool. */
    fun landOn(fromPractice: Boolean, shown: Set<LyricsTool>, bar: RemoteTarget): RemoteTarget =
        if (fromPractice) requester(LyricsTool.STUDY) else to?.takeIf { it in shown }?.let(::requester) ?: bar
}

/** The remote's place on [tool], asked for by name, which [remote] keeps as the last tool it was on. */
private fun Modifier.remoteOn(remote: RemoteOnBar, tool: LyricsTool): Modifier =
    remoteTarget(remote.requester(tool)).onFocusChanged { remote.focused(tool, it.hasFocus) }

/**
 * Where the remote goes Up while a menu is open, which its own search for what's above would miss: the card's last row, which can lie
 * under the card's fold, and the speech model's offer over the bar, which it'd pass over to reach the card.
 */
private class MenuEnds {
    /** The last row of the open card. */
    val last = FocusRequester()

    /** The offer's button. */
    val offer = FocusRequester()

    /** From the bar: the offer when it shows, else the card's last row. Its own search, with no menu. */
    fun fromBar(menu: BarMenu?, model: ModelOffer?): FocusRequester = when {
        menu == null -> FocusRequester.Default
        model != null -> offer
        else -> last
    }

    /** From the offer: the card's last row, with a menu open. */
    fun fromOffer(menu: BarMenu?): FocusRequester = if (menu == null) FocusRequester.Default else last
}

internal const val LYRICS_BAR_TAG = "lyrics-bar"

/** Which of the bar's ends have tools past them, and so fade: the [start] and the [end], as the language reads. */
internal data class BarEnds(val start: Boolean, val end: Boolean)

/** The ends of the bar that fade, for the tests. */
internal val BarEndsFaded = SemanticsPropertyKey<BarEnds>("BarEndsFaded")

/** Fades the [ends] that have tools past them, so a bar that scrolls shows it, with no word or arrow for it. */
internal fun Modifier.fadedEnds(ends: BarEnds): Modifier = if (!ends.start && !ends.end) this else graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    val fade = BAR_END_FADE.toPx()
    val ltr = layoutDirection == LayoutDirection.Ltr
    // Black keeps what's under it, clear rubs it out.
    if (if (ltr) ends.start else ends.end) drawRect(Brush.horizontalGradient(0f to Color.Transparent, 1f to Color.Black, startX = 0f, endX = fade), size = Size(fade, size.height), blendMode = BlendMode.DstIn)
    if (if (ltr) ends.end else ends.start) {
        drawRect(Brush.horizontalGradient(0f to Color.Black, 1f to Color.Transparent, startX = size.width - fade, endX = size.width), topLeft = Offset(size.width - fade, 0f), size = Size(fade, size.height), blendMode = BlendMode.DstIn)
    }
}

/** How far in from an end of the bar its tools fade out, where more are past it. */
private val BAR_END_FADE = 20.dp

/**
 * The bar's tools in a row in [room] pixels. Where they don't all fit, they spread apart, the same gap between each, until the
 * bar's end falls across the middle of the next one, so half of it peeks out under the fade at that end.
 */
@Composable
internal fun PeekingRow(room: Int, modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val tools = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val gap = peekGap(tools.map { it.width }, room)
        // As tall as the tallest tool; max() rather than a comparison here, as which of two equal heights wins makes no difference.
        val height = tools.fold(0) { tallest, tool -> max(tallest, tool.height) }
        layout(tools.sumOf { it.width } + gap * (tools.size - 1), height) {
            var x = 0
            for (tool in tools) {
                tool.placeRelative(x, (height - tool.height) / 2)
                x += tool.width + gap
            }
        }
    }
}

/**
 * The gap between tools [widths] wide in [room], so the most of them that can be whole are, with the middle of the next one at
 * the room's end. None where they all fit, or where not even the first is whole beside half the next.
 */
internal fun peekGap(widths: List<Int>, room: Int): Int {
    if (widths.sum() <= room) return 0
    val whole = (widths.size - 1 downTo 1).firstOrNull { widths.take(it).sum() + widths[it] / 2 <= room } ?: return 0
    return (room - widths.take(whole).sum() - widths[whole] / 2) / whole
}

/** Brings a tool into the bar's view with [margin] pixels to spare at each end, clear of the fades there, where it has the room. */
internal class ClearOfFade(private val margin: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val before = offset - margin
        val after = offset + size + margin - containerSize
        return when {
            before < 0f && after > 0f -> 0f
            before < 0f -> before
            // Under the end fade it scrolls on; clear of both, not at all.
            else -> max(after, 0f)
        }
    }
}

/** The bar's tools in a row: what helps read the words, the visuals, floating, putting them in time, and what they follow. */
@Composable
private fun BarTools(
    state: UiState,
    actions: ScreenActions,
    syncing: Boolean,
    menu: BarMenu?,
    onMenuChange: (BarMenu?) -> Unit,
    onSync: () -> Unit,
    bar: RemoteTarget,
    remote: RemoteOnBar,
    landOn: () -> RemoteTarget,
    scroll: ScrollState,
    /** Where Up from the bar goes while a menu is open. */
    menuEnds: MenuEnds
) {
    val tools = toolsIn(state)
    // In a window too narrow for every tool, the bar scrolls rather than squeeze its last ones below a finger's width (Issue #1404).
    // It fades out at an end with more tools past it, where the next tool peeks out from under the fade, so it's seen to be there.
    val ends = BarEnds(start = scroll.canScrollBackward, end = scroll.canScrollForward)
    BoxWithConstraints(
        modifier = Modifier.testTag(LYRICS_BAR_TAG)
            .semantics { set(BarEndsFaded, ends) }
            // The bar's own inset stays put, so scrolled to the end, its last tool is whole and that end has nothing to fade.
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        // The row and its tools only join the screen when BoxWithConstraints measures them.
        LaunchedEffect(remote.focusBar) {
            if (remote.focusBar) {
                remote.focusBar = false
                landOn().requestFocus()
            }
        }
        val room = constraints.maxWidth
        val fade = with(LocalDensity.current) { BAR_END_FADE.toPx() }
        // A tool the keyboard or the remote comes to scrolls clear of the fade, so only the one peeking is ever under it.
        CompositionLocalProvider(LocalBringIntoViewSpec provides remember(fade) { ClearOfFade(fade) }) {
            PeekingRow(
                room,
                Modifier.fadedEnds(ends).horizontalScroll(scroll)
                    // Set Up on the buttons inside the scroll, not on the scroll container's own focus target.
                    .remoteTarget(bar).focusGroup()
                    .focusProperties { up = menuEnds.fromBar(menu, state.singingModel) }
            ) {
                // Offline, what needs the internet waits for it: said once, here, rather than by each part failing.
                if (state.offline) Offline(Modifier.size(48.dp))
                if (LyricsTool.LEARN in tools) {
                    BreathingButton(state.learning.translating, R.drawable.ic_translate, R.string.lyrics_learn, selected = menu == BarMenu.LEARN, modifier = Modifier.remoteOn(remote, LyricsTool.LEARN), onClick = { onMenuChange(if (menu == BarMenu.LEARN) null else BarMenu.LEARN) })
                }
                if (LyricsTool.STUDY in tools) {
                    BreathingButton(state.chords.loading, R.drawable.ic_school, R.string.lyrics_study, selected = menu == BarMenu.STUDY, modifier = Modifier.remoteOn(remote, LyricsTool.STUDY), onClick = { onMenuChange(if (menu == BarMenu.STUDY) null else BarMenu.STUDY) })
                }
                VisualsButton(
                    state.visuals, selected = menu == BarMenu.VISUALS, hears = state.visualsPlay.hears, modifier = Modifier.remoteOn(remote, LyricsTool.VISUALS),
                    onClick = {
                        if (state.visuals) {
                            onMenuChange(if (menu == BarMenu.VISUALS) null else BarMenu.VISUALS)
                        } else {
                            // On, they draw the screen afresh over them, so the remote is sent back to their button.
                            remote.land(LyricsTool.VISUALS)
                            actions.onVisualsChange(true)
                        }
                    }
                )
                if (LyricsTool.FLOAT in tools) {
                    IconButton(onClick = actions.onFloat, modifier = Modifier.remoteOn(remote, LyricsTool.FLOAT)) { AppIcon(R.drawable.ic_float, contentDescription = stringResource(R.string.floating_float)) }
                }
                if (LyricsTool.SYNC in tools) {
                    LitButton(syncing, R.drawable.ic_timer, stringResource(R.string.lyrics_sync), Modifier.remoteOn(remote, LyricsTool.SYNC), onClick = onSync)
                }
                SyncSource(state, actions, remote)
            }
        }
    }
}

/**
 * Over the bar's place, the problem the words shown have, offered to be reported by itself from now on,
 * or the words that were moved when [problems] is only that: Crosstune put them right itself, so the
 * user has nothing wrong in front of them to be asked about. It comes in as it's seen, taking no tap for
 * [OFFER_ARM_MS], so one aimed at the bar behind it never lands on Yes. Close is for now, not for good.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReportOffer(problems: Set<SongProblem>, actions: ScreenActions, onAnswered: () -> Unit, modifier: Modifier = Modifier) {
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(OFFER_ARM_MS)
        armed = true
    }
    val shown by animateFloatAsState(if (armed) 1f else 0f, tween(OFFER_ARM_MS.toInt()), label = "report offer")
    // Over the biggest fonts the words take the width, and the buttons the line under them.
    val stacked = LocalDensity.current.fontScale > 1.3f
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
        shape = MaterialTheme.shapes.extraLarge,
        shadowElevation = 6.dp,
        modifier = modifier.padding(bottom = 8.dp).graphicsLayer { alpha = 0.4f + 0.6f * shown }
    ) {
        FlowRow(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 20.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
        ) {
            Text(
                stringResource(if (problems == setOf(SongProblem.SUNG_OFF)) R.string.auto_report_offer_words_off else R.string.auto_report_offer),
                style = MaterialTheme.typography.bodyMedium,
                modifier = if (stacked) Modifier.fillMaxWidth().padding(top = 8.dp) else Modifier.weight(1f)
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { if (armed) { onAnswered(); actions.onAllowAutoReports(true) } }) {
                    AppIcon(R.drawable.ic_check, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.auto_report_yes))
                }
                IconButton(onClick = { if (armed) { onAnswered(); actions.onCloseAutoReportOffer() } }) { AppIcon(R.drawable.ic_close, contentDescription = stringResource(R.string.auto_report_not_now)) }
            }
        }
    }
}

/** How long the offer to report problems takes no tap, as it comes in. */
private const val OFFER_ARM_MS = 500L

/**
 * Over the bar, while the words can't be lined up to the singing for want of the speech model,
 * which isn't fetched on mobile data by itself: fetched by hand, on any network.
 */
@Composable
private fun SingingModelOffer(offer: ModelOffer, actions: ScreenActions, focus: FocusRequester, above: FocusRequester, tv: Boolean, onFocus: (Boolean) -> Unit) {
    val close = remember { FocusRequester() }
    var downloadFocused by remember { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
        shape = MaterialTheme.shapes.extraLarge,
        shadowElevation = 6.dp,
        // What's in it goes Up to [above], the card's last row with a menu open.
        modifier = Modifier.onFocusChanged { onFocus(it.hasFocus) }.focusProperties { up = above }.padding(bottom = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 20.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
            Text(
                stringResource(if (offer == ModelOffer.FAILED) R.string.singing_model_failed else R.string.singing_model_offer),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f, fill = false)
            )
            Spacer(Modifier.width(12.dp))
            if (offer == ModelOffer.FETCHING) {
                CircularProgressIndicator(strokeWidth = 3.dp, modifier = Modifier.padding(12.dp).size(24.dp))
            } else {
                Button(
                    onClick = {
                        // The spinner replaces Download, but Not now stays in the same place.
                        if (tv && downloadFocused) close.requestFocus()
                        actions.onFetchSingingModel()
                    },
                    modifier = Modifier.focusRequester(focus).onFocusChanged { downloadFocused = it.isFocused }
                ) {
                    AppIcon(R.drawable.ic_download, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.singing_model_download))
                }
            }
            // Fetching, it has no button but this to stop on.
            IconButton(
                onClick = actions.onCloseSingingModel,
                modifier = Modifier.focusRequester(close).then(if (offer == ModelOffer.FETCHING) Modifier.focusRequester(focus) else Modifier)
            ) { AppIcon(R.drawable.ic_close, contentDescription = stringResource(R.string.singing_model_close)) }
        }
    }
}

/** What the sheet about the whole song shows: what it means, its words to know, or its artist. */
internal enum class SongTab(@StringRes val label: Int) {
    MEANING(R.string.song_tab_meaning),
    WORDS(R.string.song_tab_words),
    ARTIST(R.string.song_tab_artist)
}

/**
 * Words with no lines of their own fade out at the top and bottom as a whole, rather than being cut
 * off mid-line under the song or at the bottom.
 */
private fun Modifier.fadedEdges(): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    val top = 32.dp.toPx() / size.height
    val bottom = (BAR_FADE.toPx() / size.height).coerceAtMost(1f - top)
    drawRect(Brush.verticalGradient(0f to Color.Transparent, top to Color.Black, 1f - bottom to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
}

/** How far down the darker shade behind the song reaches, below the phone's bar: just past the song. */
private val HEADER_SHADE = 72.dp

/** The last words fade out over this much, at the bottom of where they end. */
private val BAR_FADE = 32.dp

/**
 * Each line of [list] fades out as it nears the top or bottom, by where it sits, rather than being
 * cut off mid-line under the song or at the bottom. Line by line, as fading the whole list at once
 * redraws all of it into a layer every frame, which a TV can't keep up with.
 */
private fun Modifier.fadedAtEdges(list: LazyListState, index: Int): Modifier = graphicsLayer {
    val info = list.layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.index == index } ?: return@graphicsLayer
    val middle = item.offset + item.size / 2f
    alpha = (minOf(middle - info.viewportStartOffset, info.viewportEndOffset - middle) / EDGE_FADE.toPx()).coerceIn(0f, 1f)
    // Faded line by line, with no layer of its own to fade.
    compositingStrategy = CompositingStrategy.ModulateAlpha
}

/** How far from the top or bottom a line's middle is when it starts to fade. */
private val EDGE_FADE = 40.dp

/** The darkest the ground over the visuals goes, so they never vanish altogether. */
internal const val MAX_VISUALS_SHADE = 0.9f

/** How long the song's info and the bar stay after the last touch or remote key. */
private const val TOOLS_SHOWN_MS = 5_000L

/** How long the song's info and the bar take to fade in and out. */
private const val TOOLS_FADE_MS = 400

/** The remote's keys that tap what has the focus. */
private val SELECT_KEYS = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

/** How far across the song is swiped, of its width, to go on to the next song or back. */
private const val SKIP_SWIPE_FRACTION = 0.25f

/** How much less the song moves when swiped where there's no song to go to. */
private const val SKIP_RESISTANCE = 4f

private const val SKIP_OUT_MS = 180

/** How long a song swiped away waits for the next one before it comes back. */
private const val SKIP_WAIT_MS = 1_500L

/** Room under the words, so the last of them can be scrolled clear of the bar over them. */
private val BAR_ROOM = 88.dp

/** Whether anything that helps read the words is switched on, and so shown under them. */
private val Learning.shows get() = translation || (script != null && reads)

/**
 * How the words show, set here: how big they are, whether a script that reads otherwise shows as
 * written, in kana or in Latin letters, and what else helps read them, which is readings over them
 * for Japanese and Chinese, which Korean, read as written, doesn't need; Latin letters for all
 * three; and a translation, for any.
 */
@Composable
private fun LearnMenu(open: Boolean, state: UiState, actions: ScreenActions, last: FocusRequester) {
    if (!open) return
    val learning = state.learning
    MenuCard("lyrics-display-options", vertical = 16.dp) {
        WordsOptions(
            learning, actions, state.wordsCentered, folded = true, last = last,
            // What's set once and left waits with the sizes, so the menu fits over the words without scrolling.
            more = {
                if (learning.translation) UntranslatedRow(learning.untranslated, actions.onUntranslatedChange)
                LinesEarlyRow(state.linesEarlyMs, actions.onLinesEarlyChange, Modifier.focusRequester(last))
            }
        ) {
            // Under the layer they change: the language the words are put into, and who translates.
            if (learning.translation) {
                TranslateIntoRow(learning.into, actions.onTranslateIntoChange)
                // Signed in with ChatGPT, it or Google Translate; without, Google Translate is all there is.
                if (state.chatGpt.email != null) TranslationSourceRow(learning.chatGptTranslation, actions.onChatGptTranslationChange)
            }
        }
    }
}

/** Whether the words are centered: as picked, else on a TV, where they read better from the couch. */
internal val UiState.wordsCentered get() = learning.centered ?: (phone == Phone.TV)

/**
 * The same display controls in the lyrics menu and in the floating lyrics' settings; [centered] is null where words have no
 * alignment to pick. [folded], the sizes, the alignment and [more] wait behind one row; [underLayers] goes right under the layers.
 */
@Composable
internal fun WordsOptions(
    learning: Learning,
    actions: ScreenActions,
    centered: Boolean? = null,
    folded: Boolean = false,
    more: @Composable () -> Unit = {},
    last: FocusRequester? = null,
    underLayers: @Composable () -> Unit = {}
) {
    val script = learning.script
    if (script != null) {
        MenuCaption(R.string.lyrics_show_as)
        WordsAsPicker(script, learning.showsAs, actions.onWordsAsChange, learning.fromRomaji)
    }
    // Readings go over words as written, in the scripts that read otherwise.
    val readings = (script == Script.JAPANESE || script == Script.CHINESE) && learning.showsAs == WordsAs.WRITTEN
    LayerChips(learning, actions, readings)
    if (script == Script.JAPANESE && (learning.romanized || learning.showsAs == WordsAs.LATIN)) {
        MenuSwitch(R.string.lyrics_romaji_typed, learning.romajiTyped, icon = null, style = MaterialTheme.typography.bodyMedium, modifier = Modifier, onChange = actions.onRomajiTypedChange)
    }
    if (script == Script.JAPANESE && learning.showsAs == WordsAs.KANA) {
        MenuSwitch(R.string.lyrics_katakana_as_hiragana, learning.katakanaAsHiragana, icon = null, style = MaterialTheme.typography.bodyMedium, modifier = Modifier, onChange = actions.onKatakanaAsHiraganaChange)
    }
    underLayers()
    WordsSizes(learning, actions, centered, readings && learning.readings, folded, last, more)
}

/** What can be added to the words, a chip each: [readings] over them, Latin letters over any that aren't in them, and a translation. */
@Composable
private fun LayerChips(learning: Learning, actions: ScreenActions, readings: Boolean) {
    val script = learning.script
    // Named as "Show as" is, so Latin letters here read as a line added, not as the words shown another way.
    if (script != null) MenuCaption(R.string.lyrics_add)
    val widthOf = rememberTextWidth()
    val glyph = MaterialTheme.typography.titleMedium
    val iconWidth = with(LocalDensity.current) { CHIP_ICON.roundToPx() }
    val layers = buildList {
        if (readings) {
            val letter = if (script == Script.JAPANESE) "あ" else "拼"
            add(ChipLayer(stringResource(R.string.lyrics_reading_options), R.string.lyrics_readings, learning.readings, actions.onReadingsChange, widthOf(letter, glyph)) { style ->
                Text(letter, style = style)
            })
        }
        if (script != null && learning.showsAs != WordsAs.LATIN) {
            add(ChipLayer(stringResource(R.string.lyrics_display_latin), R.string.lyrics_romanized, learning.romanized, actions.onRomanizedChange, widthOf("Aa", glyph)) { style ->
                Text("Aa", style = style)
            })
        }
        add(ChipLayer(stringResource(R.string.lyrics_translation), R.string.lyrics_translation, learning.translation, actions.onTranslationChange, iconWidth) { _ ->
            AppIcon(R.drawable.ic_translate, contentDescription = null, modifier = Modifier.size(CHIP_ICON))
        })
    }
    val label = MaterialTheme.typography.labelSmall
    val sidePadding = with(LocalDensity.current) { CHIP_SIDE_PADDING.roundToPx() }
    // Side by side while each label, or its glyph if that's wider, fits whole in its share of the row; else one under another,
    // each with the whole row and its label beside its glyph, rather than a label cut short.
    SideBySideIfTheyFit(layers.map { maxOf(widthOf(it.label, label), it.glyphWidth) + sidePadding * 2 }, CHIP_GAP, Modifier.fillMaxWidth().padding(bottom = 4.dp)) { sideBySide, width ->
        if (sideBySide) {
            Row(horizontalArrangement = Arrangement.spacedBy(CHIP_GAP), modifier = Modifier.fillMaxWidth()) {
                layers.forEach { LayerChip(it, stackedSize = null, Modifier.weight(1f)) }
            }
        } else {
            val size = rememberStackedSize(layers.map { it.label to 0 }, width)
            Column(verticalArrangement = Arrangement.spacedBy(CHIP_GAP), modifier = Modifier.fillMaxWidth()) {
                layers.forEach { LayerChip(it, size, Modifier.fillMaxWidth()) }
            }
        }
    }
}

/**
 * [content], told whether [needs], a width each in pixels, all fit side by side across the row, [gap] apart, and how wide the row is: each in its equal
 * share of it, as a row of equal weights gives one. It counts in the pixels the layout works in, which round every gap and
 * padding by themselves and give an item a pixel less than its share where the row doesn't divide, so a label a pixel short
 * is never judged to fit and then drawn on two lines.
 */
@Composable
private fun SideBySideIfTheyFit(needs: List<Int>, gap: Dp, modifier: Modifier, content: @Composable (sideBySide: Boolean, width: Int) -> Unit) {
    val gapWidth = with(LocalDensity.current) { gap.roundToPx() }
    BoxWithConstraints(modifier) {
        val share = (constraints.maxWidth - gapWidth * (needs.size - 1)) / needs.size
        content(needs.all { it <= share }, constraints.maxWidth)
    }
}

/**
 * The size the labels of one stack share: the largest, down to the size they have at the usual font, at which each of them fits
 * on one line in the room a stack of [width] pixels leaves it, less what comes after it ([labels] pair each with that).
 * One size for the stack, as its glyphs share one slot, so one label is never smaller than the next only because it is longer.
 */
@Composable
private fun rememberStackedSize(labels: List<Pair<String, Int>>, width: Int): TextUnit {
    val widthOf = rememberTextWidth()
    val density = LocalDensity.current
    val beside = with(density) { STACKED_GAP.roundToPx() * 3 + STACKED_GLYPH.roundToPx() }
    return rememberLargestSize(MaterialTheme.typography.labelSmall, Triple(widthOf, labels, width)) { sized ->
        labels.all { (label, after) -> widthOf(label, sized) <= width - beside - after }
    }
}

/** The room a stacked chip or choice gives its glyph, whatever it is. */
private val STACKED_GLYPH = 24.dp

/** Between the layers' chips, beside or under each other. */
private val CHIP_GAP = 8.dp

/** What a chip keeps clear at each side of its label. */
private val CHIP_SIDE_PADDING = 4.dp

/** What a stacked chip or choice keeps clear at its start, and between its glyph and its label. */
private val STACKED_GAP = 12.dp

/** How big the translate icon is: not text, so it keeps its own size. */
private val CHIP_ICON = 22.dp

/** A layer that can go over the words: what its chip says, what a screen reader calls it, whether it's on, and how wide its glyph is, in pixels. */
internal class ChipLayer(val label: String, @StringRes val name: Int, val on: Boolean, val onChange: (Boolean) -> Unit, val glyphWidth: Int, val glyph: @Composable (TextStyle) -> Unit)

/** How big each layer is and where the words sit, then [more]; [folded], behind one row until it's tapped, so the menu stays short. */
@Composable
private fun WordsSizes(learning: Learning, actions: ScreenActions, centered: Boolean?, readings: Boolean, folded: Boolean, last: FocusRequester?, more: @Composable () -> Unit) {
    var open by rememberSaveable { mutableStateOf(!folded) }
    if (folded) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            // The card's last row while it's folded, which is what Up from the bar is to land on; unfolded, the last of what it holds is.
            modifier = Modifier.fillMaxWidth().then(if (last != null && !open) Modifier.focusRequester(last) else Modifier).ringRoom {
                heightIn(min = 48.dp).clickable(role = Role.Button) { open = !open }
                    // Said as folded or not, rather than as a switch that's on or off.
                    .semantics { if (open) collapse { open = false; true } else expand { open = true; true } }
            }
        ) {
            AppIcon(R.drawable.ic_tune, contentDescription = null, modifier = Modifier.padding(end = 12.dp).size(22.dp))
            Text(stringResource(R.string.more_button), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            AppIcon(R.drawable.ic_expand_more, contentDescription = null, modifier = Modifier.size(20.dp).flipWhen(open))
        }
    }
    if (open) {
        SizeSlider(R.string.lyrics_words_size, learning.wordsScale, MIN_WORDS_SCALE..MAX_WORDS_SCALE, actions.onWordsScaleChange)
        if (centered != null) AlignPicker(centered, actions.onWordsCenteredChange)
        if (readings) {
            SizeSlider(R.string.lyrics_reading_size, learning.readingScale, MIN_READING_SCALE..MAX_READING_SCALE, actions.onReadingScaleChange)
        }
        if (learning.translation) {
            SizeSlider(R.string.lyrics_translation_size, learning.translationScale, MIN_WORDS_SCALE..MAX_WORDS_SCALE, actions.onTranslationScaleChange)
        }
        more()
    }
}

/** Whether the words sit at the start of the line or in its middle, an icon each so there's nothing to read. */
@Composable
private fun AlignPicker(centered: Boolean, onChange: (Boolean) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        listOf(false to (R.drawable.ic_format_align_left to R.string.lyrics_align_start), true to (R.drawable.ic_format_align_center to R.string.lyrics_align_center))
            .forEachIndexed { index, (middle, look) ->
                SegmentedButton(
                    selected = centered == middle,
                    onClick = { onChange(middle) },
                    shape = SegmentedButtonDefaults.itemShape(index, 2),
                    modifier = Modifier.heightIn(min = 48.dp),
                    icon = {}
                ) {
                    AppIcon(look.first, contentDescription = stringResource(look.second), modifier = Modifier.size(20.dp))
                }
            }
    }
}

/**
 * A layer over the words, switched by tapping it and lit while it's on. Its label is under its icon, or [stacked], with the
 * chip across the whole row, beside it, where the row has no room for the label under it.
 */
@Composable
@VisibleForTesting
internal fun LayerChip(layer: ChipLayer, stackedSize: TextUnit?, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    val description = stringResource(layer.name)
    val chip = modifier.heightIn(min = if (stackedSize != null) 48.dp else 56.dp).clip(shape)
        .then(if (layer.on) Modifier.background(colors.secondaryContainer) else Modifier.border(1.dp, colors.outlineVariant, shape))
        .toggleable(layer.on, interactionSource = null, indication = focusRing(shape), role = Role.Switch, onValueChange = layer.onChange)
        .semantics { contentDescription = description }
    CompositionLocalProvider(LocalContentColor provides if (layer.on) colors.onSecondaryContainer else colors.onSurfaceVariant) {
        if (stackedSize != null) {
            StackedWords({ layer.glyph(MaterialTheme.typography.labelLarge) }, layer.label, stackedSize, chip, after = {})
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = chip.padding(horizontal = CHIP_SIDE_PADDING, vertical = 8.dp)) {
                // At least an icon's height, and taller with a letter at a large font, which a fixed height cuts off.
                Box(Modifier.heightIn(min = 24.dp), contentAlignment = Alignment.Center) { layer.glyph(MaterialTheme.typography.titleMedium) }
                Text(layer.label, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

/**
 * A glyph and its label from the start, one beside the other: how a stacked chip and a stacked choice both lie, so the two
 * stacks one under the other line up on the glyphs' left edge and the labels'. The label is [size], the one its whole stack shares. [after] goes behind the label.
 */
@Composable
private fun StackedWords(glyph: @Composable () -> Unit, label: String, size: TextUnit, modifier: Modifier, after: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(STACKED_GAP), modifier = modifier.padding(horizontal = STACKED_GAP, vertical = 8.dp)) {
        // An icon's room whatever the glyph is, so the labels start at one place; a letter keeps its size at any font, as an icon
        // does, so a large font's room goes to the label, which is what the words are.
        val density = LocalDensity.current
        Box(Modifier.size(STACKED_GLYPH), contentAlignment = Alignment.Center) {
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1f)) { glyph() }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The mark is measured before the label, which takes what's left, so a narrow window never squeezes the mark out.
            Text(
                label, style = MaterialTheme.typography.labelSmall.copy(fontSize = size), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            after()
        }
    }
}

/** A slider's usable range, labeled from 1% to 100% without shrinking its actual minimum. */
internal fun sizeShare(scale: Float, range: ClosedFloatingPointRange<Float>): Float {
    if (range.endInclusive <= range.start) return 0.01f
    val position = ((scale - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
    return 0.01f + position * 0.99f
}

/** A few words over what follows in a menu, small and quiet. */
@Composable
private fun MenuCaption(@StringRes text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 8.dp)
    )
}

/**
 * How big something is, slid within its readable [range], labeled from 1% to 100%.
 */
@Composable
internal fun SizeSlider(@StringRes label: Int, scale: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float, Boolean) -> Unit, @DrawableRes icon: Int = R.drawable.ic_format_size, description: String? = null) {
    val size = stringResource(label)
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppIcon(icon, contentDescription = null, modifier = Modifier.padding(end = 6.dp).size(18.dp))
            LabelAndValue(label = { LabelText(size, style = MaterialTheme.typography.bodyMedium) }, modifier = Modifier.weight(1f)) {
                Text(NumberFormat.getPercentInstance().format(sizeShare(scale, range)), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
        var latest by remember { mutableFloatStateOf(scale) }
        AppSlider(
            value = scale,
            onValueChange = {
                latest = it
                onChange(it, false)
            },
            onValueChangeFinished = { onChange(latest, true) },
            valueRange = range,
            modifier = Modifier.fillMaxWidth().slidesSideways().semantics { contentDescription = description ?: size }
        )
    }
}

/**
 * The song's lines, to choose which to learn, with how many are kept, once any are, and the song to
 * practise, with how many are due; with none kept, practising it chooses them first. Then its chords.
 */
@Composable
private fun StudyMenu(open: Boolean, state: UiState, actions: ScreenActions, onChooseLines: (Boolean) -> Unit, onClose: () -> Unit, last: FocusRequester) {
    if (!open) return
    MenuCard("lyrics-study-options") {
        val song = state.lyricsFor
        val here = if (song == null) emptyList() else state.savedLines.filter { it.isOf(song) }
        if (here.isNotEmpty()) {
            MenuAction(R.drawable.ic_playlist_add, R.string.choose_lines, trailing = here.size.toString(), accent = false, modifier = Modifier) {
                onClose()
                onChooseLines(false)
            }
        }
        // Only lines with their meaning, or that can be heard, can be practised; with none, they're chosen first.
        val practisable = here.filter { it.practisable }
        val due = practisable.cardsDueCount(System.currentTimeMillis(), state.cardTypes)
        MenuAction(
            R.drawable.ic_play, R.string.practice_song,
            trailing = if (due > 0) stringResource(R.string.practice_due, due) else null,
            accent = true,
            modifier = Modifier,
        ) {
            onClose()
            if (practisable.isEmpty()) onChooseLines(true) else actions.onPractiseSong()
        }
        // Chords are learned like lines are, so they're switched on here.
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        MenuSwitch(R.string.lyrics_chords, state.chords.on, R.drawable.ic_chords, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.focusRequester(last), onChange = actions.onChordsChange)
    }
}

/** The lines of the song whose words show, to choose which to learn; practised after when [practise]. */
@Composable
@NonRestartableComposable
private fun ChooseLinesSheet(song: MusicMetadata, state: UiState, actions: ScreenActions, practise: Boolean, opener: RemoteTarget, onDismiss: () -> Unit) {
    // Use the same cover as the lyrics header, even when only the player has found it.
    val texts = state.lyricLines.map { it.text }.ifEmpty { state.lyrics.lines() }
    val words = state.learning.wordsToKnow?.value.orEmpty().map { it.word }
    ChooseLinesSheet(
        song, texts, words, state.savedLines.filter { it.isOf(song) }, actions.loadArtwork, practise,
        onSave = { add, remove -> actions.onChooseLines(add, remove, practise) }, onDismiss = onDismiss, opener = opener
    )
}

/**
 * [song]'s lines, each once, to choose which to learn: those [kept] checked, and after them the rest
 * kept that aren't among them, words or lines sung otherwise now, to let go. With none kept yet,
 * those worth it are checked to start with. Each says how many times it's sung, and whether it has
 * words worth knowing. Saved, or practised when [practise], what changed is given to [onSave].
 * Put away, it gives the remote back to [opener], what opened it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChooseLinesSheet(
    song: MusicMetadata,
    texts: List<String>,
    words: List<String>,
    kept: List<SavedLine>,
    loadArtwork: suspend (String) -> ImageBitmap?,
    practise: Boolean,
    onSave: (add: List<Int>, remove: List<SavedLine>) -> Unit,
    onDismiss: () -> Unit,
    opener: RemoteTarget? = null
) {
    val lines = remember(texts, words) { songLines(texts, words) }
    val keptLines = kept.filter { it.line == null }
    val keptOf = { line: SongLine -> keptLines.firstOrNull { it.text.trim() == line.text } }
    // Kept, but not a line of the words shown: a word, or a line sung otherwise now.
    val others = kept.filter { saved -> saved.line != null || lines.none { it.text == saved.text.trim() } }
    // With none kept yet, those worth it start ticked; what the user ticks or unticks is kept by its words, so it stays
    // when lines before it go, as another copy times the words, and lines written anew, as in their own script, start as the rest.
    val tickAll = remember(song.identity) { kept.isEmpty() }
    val ticks = remember(song.identity) { mutableStateMapOf<String, Boolean>() }
    val ticked = { line: SongLine -> ticks[line.text] ?: (tickAll && !line.filler) }
    val picked = lines.filter(ticked).map { it.index }
    val dropped = remember(song.identity) { mutableStateListOf<SavedLine>() }
    // Kept lines may gain timestamps while the sheet is open, so match dropped ones by identity rather than full equality.
    val isDropped = { saved: SavedLine -> dropped.any(saved::isSame) }
    val drop: (SavedLine, Boolean) -> Unit = { saved, check -> if (check) dropped.removeAll { it.isSame(saved) } else dropped.add(saved) }
    val toDrop = kept.filter(isDropped)
    ScreenSheet(onDismiss, opener) {
        Column(modifier = Modifier.padding(bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                CoverArt(song.artworkUrl, loadArtwork, size = 40.dp)
                Column(modifier = Modifier.padding(start = 12.dp)) {
                    Text(song.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(song.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                items(lines, key = { "line|${it.text}" }) { line ->
                    val saved = keptOf(line)
                    val on = if (saved != null) !isDropped(saved) else ticked(line)
                    ChoiceRow(line.text, on, onChange = { check ->
                        if (saved == null) ticks[line.text] = check else drop(saved, check)
                    }) {
                        if (line.newWords) {
                            AppIcon(R.drawable.ic_star, contentDescription = stringResource(R.string.learn_song_new_words), tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                        }
                        if (line.times > 1) {
                            val times = stringResource(R.string.learn_song_times, line.times)
                            Text(
                                "×${line.times}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 8.dp).semantics { contentDescription = times }
                            )
                        }
                    }
                }
                items(others, key = { "kept|${it.text}|${it.line}" }) { saved ->
                    ChoiceRow(saved.text, !isDropped(saved), below = saved.line, onChange = { check -> drop(saved, check) })
                }
            }
            // Practised, it needs a line to practise; saved, something to change.
            val left = kept.size - toDrop.size + picked.size
            // Through the sheet, so a Save as it goes out isn't a second put away when it's out of sight.
            val putAway = sheetPutAway(onDismiss)
            ChooseLinesButton(practise, enabled = if (practise) left > 0 else picked.isNotEmpty() || toDrop.isNotEmpty()) {
                onSave(picked, toDrop)
                putAway()
            }
        }
    }
}

/** What puts [ChooseLinesSheet] away with the lines chosen: practise them when [practise], else save them. */
@Composable
private fun ChooseLinesButton(practise: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
        Text(stringResource(if (practise) R.string.saved_practice else R.string.save_button))
    }
}

/** A line to choose, checked or not, with the line a word is sung in [below] it, and what more there is to say about it after. */
@Composable
private fun ChoiceRow(text: String, on: Boolean, onChange: (Boolean) -> Unit, below: String? = null, after: @Composable RowScope.() -> Unit = {}) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(on, role = Role.Checkbox, onValueChange = onChange)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        Checkbox(checked = on, onCheckedChange = null)
        Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
            SongLineText(text, style = MaterialTheme.typography.bodyLarge.writing(text))
            below?.let { SongLineText(it, style = MaterialTheme.typography.bodySmall.writing(it), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        after()
    }
}

/**
 * How the words show, picked from written (the script's own glyph, as 日), kana (あ, Japanese only) and Latin letters (Aa); the
 * menu stays open, to switch on more. The choices share a row while each label fits whole in its share of it;
 * else they go one under another, each across the row with its label beside its glyph, rather than a label cut short.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WordsAsPicker(script: Script, selected: WordsAs, onChange: (WordsAs) -> Unit, fromRomaji: Boolean = false) {
    val choices = buildList {
        add(AsChoice(WordsAs.WRITTEN, script.glyph, stringResource(R.string.lyrics_as_written), stringResource(R.string.lyrics_display_original)))
        if (script == Script.JAPANESE) add(AsChoice(WordsAs.KANA, "あ", stringResource(R.string.lyrics_only_kana), stringResource(R.string.lyrics_display_kana)))
        add(AsChoice(WordsAs.LATIN, "Aa", stringResource(R.string.lyrics_only_latin), stringResource(R.string.lyrics_display_latin)))
    }
    // Found in Latin letters, the words as written are ChatGPT's.
    val from = if (fromRomaji) if (script == Script.KOREAN) R.string.lyrics_from_romanized_korean else R.string.lyrics_from_romaji else null
    val widthOf = rememberTextWidth()
    val label = MaterialTheme.typography.labelSmall
    val glyph = MaterialTheme.typography.labelLarge
    val (markRoom, sideRoom) = with(LocalDensity.current) { (MARK_SIZE.roundToPx() + MARK_GAP.roundToPx()) to SEGMENT_SIDE_ROOM.roundToPx() }
    val needs = choices.map { choice ->
        val mark = if (choice.wordsAs == WordsAs.WRITTEN && from != null) markRoom else 0
        maxOf(widthOf(choice.label, label), widthOf(choice.glyph, glyph)) + mark + sideRoom * 2
    }
    // A segmented row's buttons overlap by their border.
    SideBySideIfTheyFit(needs, -SegmentedButtonDefaults.BorderWidth, Modifier.fillMaxWidth().padding(bottom = 8.dp)) { sideBySide, width ->
        if (sideBySide) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                choices.forEachIndexed { index, choice ->
                    WordsAsButton(choice, selected, index, choices.size, from, onChange)
                }
            }
        } else {
            val size = rememberStackedSize(choices.map { choice -> choice.label to if (choice.wordsAs == WordsAs.WRITTEN && from != null) markRoom else 0 }, width)
            // One group, so a screen reader says "2 of 3" and not "1 of 1" for each.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().selectableGroup()) {
                choices.forEach { choice -> WordsAsPill(choice, size, choice.wordsAs == selected, from, onChange) }
            }
        }
    }
}

/** One way the words can show: what it is, its glyph, what a screen reader calls it, and its short label. */
private class AsChoice(val wordsAs: WordsAs, val glyph: String, val name: String, val label: String)

/** What a segment keeps clear at each side of its words, as Material's own padding does. */
private val SEGMENT_SIDE_ROOM = 12.dp

/** ChatGPT's mark beside the written choice, and the space before it. */
private val MARK_SIZE = 14.dp
private val MARK_GAP = 4.dp

/** ChatGPT's mark, behind the written choice when its words were found in Latin letters. */
@Composable
@VisibleForTesting
internal fun ChatGptMark(@StringRes from: Int) {
    AppIcon(R.drawable.ic_translator_chatgpt, contentDescription = stringResource(from), modifier = Modifier.padding(start = MARK_GAP).size(MARK_SIZE))
}

/** A choice of [WordsAsPicker] in a row: its glyph over its label. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SingleChoiceSegmentedButtonRowScope.WordsAsButton(choice: AsChoice, selected: WordsAs, index: Int, count: Int, from: Int?, onChange: (WordsAs) -> Unit) {
    SegmentedButton(
        selected = selected == choice.wordsAs,
        onClick = { onChange(choice.wordsAs) },
        shape = SegmentedButtonDefaults.itemShape(index, count),
        icon = {},
        modifier = Modifier.fillMaxHeight().semantics { contentDescription = choice.name }
    ) {
        // The button lays its content's children over one another, so the mark has a row with the words to be beside them.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f, fill = false)) {
                Text(choice.glyph, style = MaterialTheme.typography.labelLarge)
                Text(choice.label, style = MaterialTheme.typography.labelSmall)
            }
            if (choice.wordsAs == WordsAs.WRITTEN && from != null) ChatGptMark(from)
        }
    }
}

/**
 * A choice of [WordsAsPicker] on a row of its own: an outline, filled while it's the one in use, as a segment is, but with
 * its glyph and label from the start, as a stacked layer chip has them, since the two stacks sit one under the other.
 */
@Composable
private fun WordsAsPill(choice: AsChoice, size: TextUnit, selected: Boolean, from: Int?, onChange: (WordsAs) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = CircleShape
    CompositionLocalProvider(LocalContentColor provides if (selected) colors.onSecondaryContainer else colors.onSurface) {
        StackedWords(
            glyph = { Text(choice.glyph, style = MaterialTheme.typography.labelLarge) },
            label = choice.label,
            size = size,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape)
                .then(if (selected) Modifier.background(colors.secondaryContainer) else Modifier)
                .border(1.dp, colors.outline, shape)
                .selectable(selected, interactionSource = null, indication = focusRing(shape), role = Role.RadioButton) { onChange(choice.wordsAs) }
                .semantics { contentDescription = choice.name },
            after = { if (choice.wordsAs == WordsAs.WRITTEN && from != null) ChatGptMark(from) }
        )
    }
}

/** While the words are being translated, or why they couldn't be. */
@Composable
private fun TranslationStatus(learning: Learning, offline: Boolean, actions: ScreenActions) {
    // While it's on its way the translate button shows it; only failing needs saying, and offline the bar says why.
    AnimatedVisibility(visible = learning.translation && learning.translationFailed && !offline, enter = Motion.appear, exit = Motion.disappear) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = actions.onRetryTranslation) {
                Icon(painterResource(R.drawable.ic_refresh), contentDescription = stringResource(R.string.lyrics_translation_failed), tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/**
 * That the chords couldn't be looked up, in words: plain words alone look like a song with no
 * chords, and the offline icon doesn't say what failed. ChordWiki's check gets its own words,
 * since a timeout and a check a person has to do are not the same, and the app does not do that
 * check. Offline they're looked up again once the internet is back, so there's nothing to tap.
 * It only hands what it's given to AnimatedVisibility, which does its own recomposing, so it
 * needs no scope of its own to skip or restart.
 */
@Composable
@NonRestartableComposable
private fun ChordsStatus(chords: ChordsState, offline: Boolean, actions: ScreenActions) {
    val said = when (chords.failure) {
        ChordFailure.WIKI_TIMEOUT -> R.string.lyrics_chords_wiki_timeout
        ChordFailure.WIKI_CHECK -> R.string.lyrics_chords_wiki_check
        null -> R.string.lyrics_chords_failed
    }
    ProblemRow(chords.on && chords.failed, said, (R.string.retry_button to actions.onRetryChords).takeIf { !offline })
}

/**
 * A problem, in words, where it happened, as it comes and goes; [action], a button's words and what it
 * does, puts it right when there's one.
 */
@Composable
private fun ProblemRow(visible: Boolean, @StringRes message: Int, action: Pair<Int, () -> Unit>?) {
    AnimatedVisibility(visible = visible, enter = Motion.appear, exit = Motion.disappear) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).semantics { liveRegion = LiveRegionMode.Polite }
        ) {
            Icon(painterResource(R.drawable.ic_error), contentDescription = null, tint = MaterialTheme.colorScheme.error)
            Text(
                stringResource(message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).padding(start = 12.dp).padding(vertical = 12.dp)
            )
            action?.let { (label, onClick) -> TextButton(onClick = onClick) { Text(stringResource(label)) } }
        }
    }
}

/** The fret the chords shown are played with a capo on, when they need one. */
@Composable
private fun CapoStatus(chords: ChordsState) {
    val capo = chords.sheet?.capo?.takeIf { chords.on && it > 0 }
    AnimatedVisibility(visible = capo != null, enter = Motion.appear, exit = Motion.disappear) {
        // Kept as it goes, so it doesn't read "Capo 0" on its way out.
        val fret = remember { intArrayOf(0) }
        capo?.let { fret[0] = it }
        Text(
            stringResource(R.string.lyrics_capo, fret[0]),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)
        )
    }
}

/**
 * Where the words' timing comes from, in the header's corner rather than over the words: the music
 * app playing the song, by its icon, or else the microphone, lit while it listens along to what
 * plays nearby and there to tap when it doesn't.
 */
@Composable
private fun SyncSource(state: UiState, actions: ScreenActions, remote: RemoteOnBar) {
    val app = state.following?.takeIf { it.app != null }
    AnimatedContent(targetState = app?.app to app?.appPackage, transitionSpec = { swap() }, label = "sync source", modifier = Modifier.remoteOn(remote, LyricsTool.SOURCE)) { (name, packageName) ->
        if (name != null) {
            AppSource(
                stringResource(R.string.lyrics_following_app, name), packageName, playing = state.following?.clock?.playing == true, enabled = true,
                modifier = Modifier, onClick = actions.onPlayPause
            )
        } else {
            ListenAlongButton(state.listeningAlong, state.microphone == MicAccess.ALLOWED, actions)
        }
    }
    // Not playing anywhere yet, the song's app starts it from here, last, as Play on its card does, and the words then follow it.
    val start = playFrom(state)
    if (start != null) {
        AppSource(
            stringResource(R.string.play_in_background, start.label()),
            start.packageName,
            playing = false,
            enabled = !state.playingResult,
            modifier = Modifier.remoteOn(remote, LyricsTool.PLAY),
            onClick = actions.onPlayResult
        )
    }
}

/**
 * A music app by its icon, or a note when it has none to show: the one the words follow, or the
 * one to play them in. Tapped, it plays or pauses the song there, which a small badge on it shows.
 */
@Composable
private fun AppSource(description: String, packageName: String?, playing: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val context = LocalContext.current
    val icon = remember(packageName) {
        packageName?.let { runCatching { context.packageManager.getApplicationIcon(it).toBitmap(96, 96).asImageBitmap() }.getOrNull() }
    }
    // Not an IconButton, which clips to a circle and would cut the badge off at its corner.
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(interactionSource = null, indication = focusRing(CircleShape), enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
    ) {
        // The badge sits on the icon's corner, inside the button.
        Box(modifier = Modifier.size(34.dp)) {
            if (icon != null) Image(icon, null, Modifier.size(28.dp).align(Alignment.Center).clip(CircleShape)) else Icon(painterResource(R.drawable.ic_music_note), null, Modifier.size(22.dp).align(Alignment.Center))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(16.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape)
            ) {
                Icon(
                    painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play),
                    contentDescription = stringResource(if (playing) R.string.lyrics_pause else R.string.lyrics_play),
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(12.dp)
                )
            }
        }
    }
}

/** The microphone: lit and beating while it listens along, plain while it doesn't, crossed out while it isn't [allowed]. */
@Composable
private fun ListenAlongButton(listening: Boolean, allowed: Boolean, actions: ScreenActions) {
    val transition = rememberInfiniteTransition(label = "listening")
    val pulse by transition.animateFloat(1f, 1.12f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "pulse")
    val background by animateColorAsState(if (listening) MaterialTheme.colorScheme.primary else Color.Transparent, label = "mic background")
    val tint by animateColorAsState(if (listening) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, label = "mic tint")
    IconButton(
        onClick = if (listening) actions.onStopListeningAlong else actions.onListenAlong,
        modifier = Modifier.graphicsLayer {
            val beat = if (listening) pulse else 1f
            scaleX = beat
            scaleY = beat
        }
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(40.dp).background(background, CircleShape)) {
            Icon(
                painterResource(if (allowed) R.drawable.ic_recognize else R.drawable.ic_recognize_off),
                contentDescription = stringResource(if (listening) R.string.lyrics_stop_listening else R.string.lyrics_listen_along),
                tint = tint,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

/** A tool of the bar, its icon breathing while what it brings is on its way: a translation, or chords. */
@Composable
private fun BreathingButton(working: Boolean, @DrawableRes icon: Int, @StringRes description: Int, selected: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val transition = rememberInfiniteTransition(label = "working")
    val breath by transition.animateFloat(1f, 0.35f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "breath")
    IconButton(onClick = onClick, modifier = modifier.semantics { this.selected = selected }) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(40.dp).background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent, CircleShape)) {
            Icon(painterResource(icon), contentDescription = stringResource(description), tint = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(22.dp).graphicsLayer { alpha = if (working) breath else 1f })
        }
    }
}

/**
 * MilkDrop visuals behind the words, lit while on: off, it turns them on; on, it opens what can be
 * done with them. On but not let [hears] the music, its dot is red, as things to fix are.
 */
@Composable
private fun VisualsButton(on: Boolean, selected: Boolean, hears: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box {
        LitButton(selected, R.drawable.ic_visuals, stringResource(if (on) R.string.visuals_options else R.string.visuals_show), modifier, onClick)
        val dot = if (hears) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
        if (on && (!selected || !hears)) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).size(4.dp).background(dot, CircleShape))
    }
}

/** A button in the bar, lit while what it does is on. */
@Composable
private fun LitButton(on: Boolean, icon: Int, description: String, modifier: Modifier, onClick: () -> Unit) {
    val background by animateColorAsState(if (on) MaterialTheme.colorScheme.primary else Color.Transparent, label = "button background")
    val tint by animateColorAsState(if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, label = "button tint")
    IconButton(onClick = onClick, modifier = modifier.semantics { selected = on }) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(40.dp).background(background, CircleShape)) {
            Icon(painterResource(icon), contentDescription = description, tint = tint, modifier = Modifier.size(22.dp))
        }
    }
}

/**
 * What can be done with the visuals while they're on: how bright they are under the words, how long
 * each shows, from swapping fast to staying on one, the next, never this one again, them alone, or off.
 */
@Composable
private fun VisualsMenu(open: Boolean, state: UiState, actions: ScreenActions, onOnlyVisuals: () -> Unit, onClose: () -> Unit, onHide: () -> Unit, last: FocusRequester) {
    if (!open) return
    MenuCard("lyrics-visuals-options") {
        // Without the microphone they can't hear the music, so they don't move to it.
        if (!state.visualsPlay.hears) {
            MenuAction(R.drawable.ic_recognize_off, R.string.fix_mic_title, trailing = null, accent = false, modifier = Modifier) {
                onClose()
                actions.onVisualsChange(true)
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
        }
        // How bright they show, counted down from all the way to nearly black, as phones count their screens'.
        val brightness = stringResource(R.string.visuals_brightness)
        Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(R.drawable.ic_shade, contentDescription = null, modifier = Modifier.padding(end = 12.dp).size(22.dp))
                LabelAndValue(label = { LabelText(brightness, style = MaterialTheme.typography.bodyLarge) }, modifier = Modifier.weight(1f)) {
                    Text(
                        NumberFormat.getPercentInstance().format(sizeShare(MAX_VISUALS_SHADE - state.visualsShade, 0f..MAX_VISUALS_SHADE)),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            // Where it was let go is kept, even before the menu has caught up with it.
            var latest by remember { mutableFloatStateOf(state.visualsShade) }
            AppSlider(
                value = MAX_VISUALS_SHADE - state.visualsShade,
                onValueChange = {
                    latest = MAX_VISUALS_SHADE - it
                    actions.onVisualsShadeChange(latest, false)
                },
                onValueChangeFinished = { actions.onVisualsShadeChange(latest, true) },
                valueRange = 0f..MAX_VISUALS_SHADE,
                modifier = Modifier.fillMaxWidth().slidesSideways().semantics { contentDescription = brightness }
            )
        }
        VisualsChangeRow(state.visualsSettings.changeMs, actions.onVisualsChangeEveryChange, modifier = Modifier.fillMaxWidth(), inset = 0.dp, icon = R.drawable.ic_timer)
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        MenuAction(R.drawable.ic_skip_next, R.string.visuals_next, trailing = null, accent = false, modifier = Modifier) {
            onClose()
            actions.onNextVisual()
        }
        MenuAction(R.drawable.ic_visibility_off, R.string.visuals_drop, trailing = null, accent = false, modifier = Modifier) {
            onClose()
            actions.onDropVisual()
        }
        MenuAction(R.drawable.ic_visuals, R.string.visuals_only, trailing = null, accent = false, modifier = Modifier) {
            onClose()
            onOnlyVisuals()
        }
        MenuAction(R.drawable.ic_close, R.string.visuals_hide, trailing = null, accent = false, modifier = Modifier.focusRequester(last)) {
            onClose()
            onHide()
            actions.onVisualsChange(false)
        }
    }
}

/** A card above the bar, the same shape as the readings one, tall enough to scroll on a short screen. */
@Composable
private fun MenuCard(tag: String, vertical: Dp = 8.dp, content: @Composable () -> Unit) {
    val maxHeight = LocalConfiguration.current.screenHeightDp.dp * 0.55f
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.large,
        shadowElevation = 6.dp,
        modifier = Modifier.padding(bottom = 12.dp).fillMaxWidth().testTag(tag)
    ) {
        Column(Modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = vertical)) {
            content()
        }
    }
}

/** One thing a card can do, with what it leads to on the right when there is any. */
@Composable
private fun MenuAction(@DrawableRes icon: Int, @StringRes label: Int, trailing: String?, accent: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth().ringRoom { heightIn(min = 48.dp).clickable(onClick = onClick) }
    ) {
        AppIcon(icon, contentDescription = null, modifier = Modifier.padding(end = 12.dp).size(22.dp))
        if (trailing == null) {
            Text(stringResource(label), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        } else {
            LabelAndValue(label = { LabelText(stringResource(label), style = MaterialTheme.typography.bodyLarge) }, modifier = Modifier.weight(1f)) {
                Text(
                    trailing,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (accent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** A setting in a card, switched as soon as it changes, and the card stays open. */
@Composable
internal fun MenuSwitch(@StringRes label: Int, on: Boolean, @DrawableRes icon: Int?, style: TextStyle, modifier: Modifier, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth().ringRoom { heightIn(min = 48.dp).toggleable(on, role = Role.Switch, onValueChange = onChange) }
    ) {
        if (icon != null) AppIcon(icon, contentDescription = null, modifier = Modifier.padding(end = 12.dp).size(22.dp))
        // Under its words where a word of theirs wouldn't fit beside it.
        LabelAndValue(label = { LabelText(stringResource(label), style = style) }, modifier = Modifier.weight(1f)) {
            Switch(checked = on, onCheckedChange = null)
        }
    }
}

/** Where the words go while they're on their way, or when there are none. */
@Composable
private fun LyricsMessage(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(contentAlignment = Alignment.Center, modifier = modifier.fillMaxSize().padding(32.dp)) { content() }
}

/** Three bars breathing where the words will be, while they're on their way. */
@Composable
private fun LoadingLines() {
    val transition = rememberInfiniteTransition(label = "loading lines")
    val breath by transition.animateFloat(0.25f, 0.6f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "breath")
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        listOf(0.8f, 0.6f, 0.7f).forEach { width ->
            Box(
                modifier = Modifier
                    .fillMaxWidth(width)
                    .height(18.dp)
                    .alpha(breath)
                    .background(MaterialTheme.colorScheme.onSurface, CircleShape)
            )
        }
    }
}

/** Words with no timings, read as a page. */
@Composable
private fun PlainLyrics(words: String, scale: Float, centered: Boolean) {
    val style = pageStyle(MaterialTheme.typography, scale, centered)
    // A line to a text, so one with a word too wide for it is made smaller, or hyphenated, on its own. Only the lines on screen are laid
    // out, each fitted as it comes on if it isn't yet, and the rest are fitted ahead, away from the screen.
    val lines = remember(words, style) { words.lines().map { FitLine.Plain(AnnotatedString(it), style) } }
    var room by remember { mutableIntStateOf(Constraints.Infinity) }
    FitAhead(lines, room)
    LazyColumn(
        Modifier
            .fillMaxSize()
            .fadedEdges()
            // The words are the point, so they read as one block rather than by line.
            .semantics(mergeDescendants = true) {},
        contentPadding = PaddingValues(start = LINE_MARGIN, end = LINE_MARGIN, top = 16.dp, bottom = BAR_ROOM)
    ) {
        items(lines) { line ->
            LineRoom(Modifier.fillMaxWidth(), Alignment.TopStart) {
                val seen = lineRoom
                SideEffect { room = seen }
                SongLineText(line.text, style = rememberFittingStyle(line), modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/** The plain page's words, at the reader's [scale]. */
internal fun pageStyle(typography: Typography, scale: Float, centered: Boolean) =
    typography.titleLarge.run { copy(fontSize = fontSize * scale, lineHeight = 34.sp * scale, textAlign = alignment(centered)) }

/** The song as the words show it, [ms] ahead, so each line, its words and chords light that much before they're sung. */
internal fun Following.ahead(ms: Long) = copy(clock = clock.copy(positionMs = clock.positionMs + ms))

/**
 * The line of [lines] being sung, or -1 before the first or while nothing says where the song is.
 * Looked at again when the next line starts, or a line timed [byEar] goes dark, so a line lights as
 * it's sung and nothing runs in between. A paused song stays where it is.
 */
@Composable
internal fun rememberSungLine(lines: List<LyricLine>, following: Following?, byEar: Boolean): Int {
    fun position() = following?.takeIf { it.timingKnown }?.clock?.positionAt(SystemClock.elapsedRealtime())
    fun sung() = position()?.let { SyncedLyrics.indexAt(lines, it, byEar) } ?: -1
    val before = remember { LitBefore() }
    val active = produceFreshState({
        // Lines put a little later as the singing's heard would light the one before again for a moment,
        // back and forth: the line lit stays lit till its new time comes, as it's that close. Moved by
        // the player, as a line tapped, it's lit at once.
        // Keep a line by number only while the words are in the same rows.
        val same = before.following == following && before.lines.map { it.text } == lines.map { it.text }
        keepCloseLine(lines, before.line?.value ?: -1, sung(), position(), sameClock = same)
    }, following, lines, byEar) {
        val changes = SyncedLyrics.changes(lines, byEar)
        // The screen can take a while to start this, and the song plays on meanwhile.
        value = keepCloseLine(lines, value, sung(), position(), sameClock = true)
        while (following?.timingKnown == true) {
            delay(following.clock.untilMs(SystemClock.elapsedRealtime()) { SyncedLyrics.nextAfter(changes, it) } ?: break)
            // A delay can wake before the playback clock reaches its next line.
            value = keepCloseLine(lines, value, sung(), position(), sameClock = true)
        }
    }
    SideEffect {
        before.following = following
        before.lines = lines
        before.line = active
    }
    return active.value
}

/** The song and the line lit as [rememberSungLine] last showed them, to keep a line close to its new time lit. */
private class LitBefore {
    var following: Following? = null
    var lines: List<LyricLine> = emptyList()
    var line: State<Int>? = null
}

private fun keepCloseLine(lines: List<LyricLine>, lit: Int, next: Int, position: Long?, sameClock: Boolean): Int =
    next.takeUnless {
        sameClock && it >= 0 && it == lit - 1 && lines.getOrNull(lit).let { line -> line != null && position?.let { at -> line.timeMs - at < MainViewModel.WORDS_OFF_MS } == true }
    } ?: lit

/**
 * Words with timing, chords or help, one line at a time. While the song is followed the line being sung is lit, those
 * sung dim behind it, and the list glides to keep it a third of the way down; tapping a line moves
 * the music app there when it can.
 */
@Composable
private fun LyricLines(
    state: UiState,
    actions: ScreenActions,
    list: LazyListState,
    syncing: Boolean,
    onStudy: (Int) -> Unit,
    /** The line being sung, which a TV's remote is handed to as the tools go. */
    sungLine: RemoteTarget,
    /** The words, for the remote when the line being sung takes no key, as a gap with nowhere to jump to doesn't. */
    words: RemoteTarget,
    /** The line last open to study, which the remote goes back to as its card goes, by [studiedLine]. */
    studied: Int?,
    studiedLine: RemoteTarget,
    /** Hands the remote on to the line being sung, as the words move on out of sight of the line it was on. */
    onLeftBehind: () -> Unit
) {
    val lines = state.lyricLines
    val timed = lines.isNotEmpty()
    val player = state.following?.takeIf { timed }
    val following = player?.ahead(state.linesEarlyMs)
    val active = rememberSungLine(lines, following, state.lyricsTimedByEar)
    // Set to, the line coming next brightens a moment before it's lit, so the eye is there first. Set
    // off, a moment of 0, that's the line lit, so none brightens ahead. A line timed word by word
    // doesn't: its words light one by one, which is hint enough, and brightening the next line among
    // them would change two lines at once, with its first word dimming again as the line is lit.
    val coming = rememberSungLine(lines, following?.ahead(state.nextLineAheadMs), state.lyricsTimedByEar)
    val texts = remember(lines, state.lyrics) { state.wordLines }
    val learning = state.learning
    val centered = state.wordsCentered
    val keys = learning.originalLineKeys.takeIf { it.size == texts.size } ?: remember(texts) { lineKeys(texts) }
    val chords = rememberChords(state.chords, texts)
    val look = WordsLook.on(state.phone)
    val scroll = remember(list) { LyricScroll() }
    val pausedAt = state.following?.pausedAt()
    // The line the remote is on, by its place in the words, or NO_LINE while it's off them.
    val remoteAt = remember { intArrayOf(NO_LINE) }
    val leftBehind by rememberUpdatedState(onLeftBehind)
    // Plain text and players without a song clock have no verse to follow.
    if (player?.timingKnown == true) {
        val third = with(LocalDensity.current) { 160.dp.roundToPx() }
        LaunchedEffect(list, active, pausedAt) {
            val now = SystemClock.elapsedRealtime()
            TimingLog.note("lit $active at $now pos ${player.clock.positionAt(now)}")
            if (!scroll.follows(active, pausedAt)) return@LaunchedEffect
            list.bringToThird(active, third)
            // The line the remote was on gone out of sight as the words moved on, the remote goes on with them, as a screen with
            // nothing in sight focused leaves a TV's own focus and its screen reader nothing to act on (Issue #1524). One still in
            // sight stays the remote's.
            if (list.outOfSight(remoteAt[0])) leftBehind()
        }
    } else {
        // Keep where the player is paused so arriving timing does not jump back to its verse.
        SideEffect { scroll.hold(pausedAt) }
    }
    val ahead = rememberLinesAhead(texts, chords, learning, look, page = following == null, centered)
    // Each line fitted to the room a line has, away from the screen, so lines scrolled to are fitted by then.
    var room by remember { mutableIntStateOf(Constraints.Infinity) }
    FitAhead(ahead, room)
    val onSyncLine = actions.onSyncLine
    val onSeekLyrics = actions.onSeekLyrics
    // The playing line and its controls can change without rebuilding the list of verses.
    val verse: @Composable LazyItemScope.(Int, String) -> Unit = { index, text ->
        // As wide as each line is laid out, so one with a word wider than that is made smaller to keep the word whole.
        LineRoom(Modifier.widthIn(max = look.width).fadedAtEdges(list, index), Alignment.TopStart) {
            val seen = lineRoom
            SideEffect { room = seen }
            val line = lines.getOrNull(index)
            val wordsAtLine = line?.words.orEmpty()
            LyricLineText(
                text,
                words = wordsAtLine,
                timeMs = line?.timeMs ?: 0L,
                nextMs = lines.knownEnd(index),
                chords = chords.getOrNull(index),
                following = following,
                place = following?.let { index.compareTo(active) },
                coming = index == coming && index > active && wordsAtLine.isEmpty(),
                // Before the first line, e.g. in an intro, none is lit, so none is dimmed either.
                waiting = active < 0,
                onSeek = lineTap(line, index, syncing, following, onSyncLine, onSeekLyrics),
                syncing = syncing,
                onStudy = { onStudy(index) },
                help = learning.helpFor(index),
                textScale = learning.wordsScale,
                centered = centered,
                look = look,
                // Before the first line, the first.
                modifier = Modifier.focusIf(timed && index == maxOf(active, 0), sungLine).focusIf(index == studied, studiedLine)
                    .onFocusChanged { if (it.hasFocus) remoteAt[0] = index }
            )
        }
    }
    LazyColumn(
        state = list,
        contentPadding = linePadding(timed),
        verticalArrangement = Arrangement.spacedBy(look.gap),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.remoteTarget(words).onFocusChanged { if (!it.hasFocus) remoteAt[0] = NO_LINE }.fillMaxSize()
    ) {
        itemsIndexed(texts, key = { index, _ -> keys[index] }, itemContent = verse)
    }
}

private fun linePadding(timed: Boolean) =
    PaddingValues(start = LINE_MARGIN, end = LINE_MARGIN, top = if (timed) 24.dp else 16.dp, bottom = if (timed) 160.dp else BAR_ROOM)

private fun List<LyricLine>.knownEnd(index: Int) =
    getOrNull(index)?.let { ChordSheets.knownEnd(it, getOrNull(index + 1)?.takeIf { next -> next.heard }?.timeMs) }

/** Tapping a timed line puts the words in time with it while syncing, or moves the music app there. */
private fun lineTap(
    line: LyricLine?,
    index: Int,
    syncing: Boolean,
    following: Following?,
    onSyncLine: (Int) -> Unit,
    onSeekLyrics: (Long) -> Unit
): (() -> Unit)? = when {
    line == null || !line.heard || following == null -> null
    syncing -> if (following.canSyncLine) ({ onSyncLine(index) }) else null
    following.canSeek && following.timingKnown -> ({ onSeekLyrics(line.timeMs) })
    else -> null
}

// Adjusting a video's lead leaves the player in place. Closing it leaves the song in place.
private data class PausedAt(val player: Long, val song: Long)

private fun Following.pausedAt() = if (clock.playing) null else PausedAt(reportedPositionMs ?: clock.positionMs, clock.positionMs)

/** While paused, follow a seek even if a timing correction put a different verse at the old row. */
private class LyricScroll {
    private var last = -1
    private var paused: PausedAt? = null

    fun hold(pausedAt: PausedAt?) {
        last = -1
        paused = pausedAt
    }

    fun follows(active: Int, pausedAt: PausedAt?): Boolean {
        val before = paused
        val moved = if (before != null && pausedAt != null) {
            before.player != pausedAt.player && before.song != pausedAt.song
        } else last != active
        last = active
        paused = pausedAt
        return moved && active >= 0
    }
}

/**
 * Puts line [index] [third] down from the top: a glide from a line on screen, as each line comes in
 * turn, and a jump to one that isn't, as when the words open partway through a song or it's moved far
 * on. A glide there lays out every line on the way, frame by frame, only for them to flash past.
 */
private suspend fun LazyListState.bringToThird(index: Int, third: Int) {
    if (layoutInfo.visibleItemsInfo.any { it.index == index }) animateScrollToItem(index, scrollOffset = -third)
    else scrollToItem(index, scrollOffset = -third)
}

/** No line, as the remote is on none of the words. */
private const val NO_LINE = -1

/**
 * Whether line [index] is out of the list's sight; never [NO_LINE]. A line the remote is on is kept laid out out of sight, for it, but
 * isn't among the lines in sight.
 */
private fun LazyListState.outOfSight(index: Int): Boolean = index != NO_LINE && layoutInfo.visibleItemsInfo.none { it.index == index }

/** Attaches [target] when [here] is true, as to the line being sung or the line last open to study. */
private fun Modifier.focusIf(here: Boolean, target: RemoteTarget): Modifier = if (here) remoteTarget(target) else this

/** The lines of the words shown, or empty when there are none, as while loading; timed words don't fall back to plain ones. */
private fun shownWordLines(state: UiState): List<String> =
    if (state.lyricLines.isEmpty() && state.lyrics.isEmpty()) emptyList() else state.wordLines

/** The room on each side of a song's lines. */
private val LINE_MARGIN = 24.dp

/** Chords already placed over the lines they were for, so words opened again have theirs on the first frame. */
@VisibleForTesting
internal val placedChords = LruCache<Pair<ChordSheet, List<String>>, List<LineChords>>(PLACED_CHORD_SHEETS)

private const val PLACED_CHORD_SHEETS = 8

/** Each of [texts]' chords while they show, worked out away from the screen, again whenever the lines change. */
@Composable
private fun rememberChords(chords: ChordsState, texts: List<String>): List<LineChords> {
    val placing = chords.sheet?.takeIf { chords.on }?.let { it to texts }
    val placed = produceFreshState({ placing?.let { placedChords[it] }.orEmpty() }, placing) {
        value = placing?.let { key ->
            placedChords[key] ?: withContext(Dispatchers.Default) { ChordSheets.place(key.first, key.second) }?.also { placedChords.put(key, it) }
        }.orEmpty()
    }
    return placed.value
}

/** What helps read a line, as switched on. */
internal class LineHelp(
    val reading: LineReading?,
    val readings: Boolean,
    val romanized: Boolean,
    val translation: String?,
    /** What shows instead of the line: its kana, or its Latin letters. */
    val instead: String? = null,
    /** How big [readings] are beside the words they're over. */
    val readingScale: Float = READING_SCALE,
    /** Whether romaji is spelled as typed rather than as said. */
    private val romajiTyped: Boolean = false,
    /** How big [translation] is, beside how it starts. */
    val translationScale: Float = 1f
) {
    /** The line in Latin letters, spelled as picked. */
    val latin get() = reading?.latin(romajiTyped)
}

internal fun Learning.helpFor(index: Int): LineHelp? {
    if (!shows) return null
    return LineHelp(lines.getOrNull(index), readings, romanized, translations.getOrNull(index).takeIf { translation }, insteadOf(index), readingScale, romajiTyped, translationScale)
}


/** How far the arrows on the strip move all the words. */
private const val NUDGE_MS = 500L

private enum class TimingPrompt { AUTOMATIC, MANUAL }

/**
 * A strip over the words while they're put in time: tap the line being sung, as often as it takes.
 * Reset puts them back as they were found, once any line was moved.
 */
@Composable
@NonRestartableComposable
private fun SyncStrip(synced: Boolean, automatic: Boolean, actions: ScreenActions, onDone: () -> Unit) {
    Strip(R.string.lyrics_sync_hint, centered = true, reason = if (automatic) R.string.lyrics_sync_reason else null) {
        IconButton(onClick = { actions.onNudgeSync(-NUDGE_MS) }) {
            AppIcon(R.drawable.ic_chevron_right, contentDescription = stringResource(R.string.lyrics_sync_earlier), modifier = Modifier.rotate(180f))
        }
        IconButton(onClick = { actions.onNudgeSync(NUDGE_MS) }) { AppIcon(R.drawable.ic_chevron_right, contentDescription = stringResource(R.string.lyrics_sync_later)) }
        if (synced) TextButton(onClick = actions.onResetSync) { Text(stringResource(R.string.lyrics_sync_reset)) }
        IconButton(onClick = onDone) { AppIcon(R.drawable.ic_check, contentDescription = stringResource(R.string.lyrics_sync_done)) }
    }
}

/** A strip over the words: they can follow the music app playing the song, once it's allowed. */
@Composable
private fun FollowOffer(actions: ScreenActions, fixing: Boolean, onDismiss: () -> Unit) {
    Strip(R.string.lyrics_follow_allow, centered = false) {
        OneTapButton(stringResource(R.string.follow_turn_on), actions.onAllowFollowing, fixing = fixing)
        IconButton(onClick = onDismiss) { AppIcon(R.drawable.ic_close, contentDescription = stringResource(R.string.dismiss_button)) }
    }
}

/** A strip over the words: what it [says], and its tools beside that, [centered] on it or a little apart. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
@NonRestartableComposable
private fun Strip(@StringRes says: Int, centered: Boolean, @StringRes reason: Int? = null, tools: @Composable RowScope.() -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        // In big type, what it says goes above its tools: squeezed beside them, it went down a letter a line, over the words.
        val stacked = LocalDensity.current.fontScale > 1.3f
        FlowRow(
            verticalArrangement = if (centered) Arrangement.Center else Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
        ) {
            val width = if (stacked) Modifier.fillMaxWidth() else Modifier.weight(1f)
            Column(if (centered) width.align(Alignment.CenterVertically) else width) {
                if (reason != null) Text(stringResource(reason), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(says), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth())
            }
            Row(verticalAlignment = Alignment.CenterVertically, content = tools)
        }
    }
}

/**
 * One line, by its [place]: the one being sung (0), one already sung (below 0), or one to come; or
 * null while nothing says where the song is, when every line reads alike, calmer, as a page.
 */
@Composable
private fun LyricLineText(
    text: String,
    place: Int?,
    coming: Boolean = false,
    words: List<TimedWord> = emptyList(),
    timeMs: Long = 0,
    nextMs: Long? = null,
    chords: LineChords? = null,
    following: Following? = null,
    onSeek: (() -> Unit)?,
    onStudy: () -> Unit,
    help: LineHelp? = null,
    waiting: Boolean = false,
    syncing: Boolean,
    textScale: Float,
    centered: Boolean,
    look: WordsLook,
    modifier: Modifier
) {
    val lit = place == 0
    // Shown in kana or Latin letters instead, as set.
    val instead = help?.instead
    val alpha by animateFloatAsState(lineAlpha(place, waiting, coming), spring(stiffness = Spring.StiffnessLow), label = "line alpha")
    val scale by animateFloatAsState(if (lit || place == null) 1f else 0.94f, spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow), label = "line scale")
    val base = lineStyle(MaterialTheme.typography.headlineSmall, look, page = place == null, textScale, centered, text)
    val drawn = remember(text, instead, help, chords, base) { drawnLine(text, instead, help, chords, base) }
    val style = rememberFittingStyle(drawn)
    Column(
        // The rows of a line are centered by their style; this centers the line where it's shorter than the screen.
        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
        modifier = modifier
            .fillMaxWidth()
            .testTag(LYRIC_LINE_TAG)
            .semantics(mergeDescendants = true) { selected = lit }
            .graphicsLayer {
                this.alpha = alpha
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(if (centered) 0.5f else 0f, 0.5f)
                // Dimmed as each word is drawn, rather than drawing the line aside first to dim it, which a TV is too slow for line after line.
                compositingStrategy = CompositingStrategy.ModulateAlpha
            }
            .lineTaps(text, onSeek, onStudy, syncing)
            .padding(vertical = 6.dp)
    ) {
        LineWords(text, instead, words, timeMs, nextMs, chords, following.takeIf { lit }, help, style)
        LineHelps(help, instead, style, look)
    }
}

/** A line of [text]'s style, as big as [look] and the words' [scale] make it: on a [page], as it is while the song isn't followed, a little smaller. */
internal fun lineStyle(headline: TextStyle, look: WordsLook, page: Boolean, scale: Float, centered: Boolean, text: String): TextStyle {
    // Words with no timings, a page to read rather than lines to follow, are a little smaller and lighter.
    val (sizeBy, weight) = if (page) 22f / 26f to FontWeight.SemiBold else 1f to FontWeight.Bold
    val size = look.size * sizeBy * scale
    return headline.copy(
        fontSize = size,
        // Rows of a line close together and lines further apart, so a line that wraps still reads as one.
        lineHeight = size * WORDS_ROWS,
        fontWeight = weight,
        // Rows of about even length, broken between words, so no word or kana is left alone on the last.
        lineBreak = LineBreak.Heading,
        textAlign = alignment(centered)
    ).writing(text)
}

/**
 * Each of [lines] as drawn, with [chords] and what helps read them as [learning] has it, and its style, for [FitAhead] to fit. Drawn again only
 * when what draws them changes, see [shownInLines], not as ChatGPT writes what a line or the song means.
 */
@VisibleForTesting
@Composable
internal fun rememberLinesAhead(lines: List<String>, chords: List<LineChords>, learning: Learning, look: WordsLook, page: Boolean, centered: Boolean): List<FitLine> {
    val headline = MaterialTheme.typography.headlineSmall
    val shown = learning.shownInLines()
    return remember(lines, chords, shown, look, page, centered, headline) {
        lines.mapIndexed { index, line ->
            val help = shown.helpFor(index)
            drawnLine(line, help?.instead, help, chords.getOrNull(index), lineStyle(headline, look, page, shown.wordsScale, centered, line))
        }
    }
}

/** Only what [helpFor] and the words' size read of it: the same while ChatGPT explains a line, the song or its artist, or answers about them. */
internal fun Learning.shownInLines() = Learning(
    readings = readings, romanized = romanized, translation = translation, readingScale = readingScale, wordsScale = wordsScale,
    translationScale = translationScale, script = script, lines = lines, translations = translations, wordsAs = wordsAs,
    romajiTyped = romajiTyped, katakanaAsHiragana = katakanaAsHiragana
)

/**
 * The brightest any color of the visuals gets under words, however bright they're set or a preset goes,
 * so the lines stand apart even over a white frame. At the usual brightness only the top fifth of a
 * preset's range goes flat, where darkening it all this far would dim everything by a fifth.
 */
internal const val VISUALS_CEILING = 0.22f

/**
 * How bright a line is by its [place]: the one being sung brightest, those to come less, those sung
 * least; set to, the one [coming] next nearly as bright a moment before it's sung. Every line alike
 * while nothing says where the song is, or [waiting] for its first line.
 */
internal fun lineAlpha(place: Int?, waiting: Boolean, coming: Boolean): Float = when {
    place == null || waiting -> 0.9f
    place == 0 -> 1f
    coming -> COMING_ALPHA
    place < 0 -> 0.4f
    else -> TO_COME_ALPHA
}

/** How bright the line coming next is a moment before it's sung, when set to. */
private const val COMING_ALPHA = 0.85f

/** How bright the lines still to come are. */
private const val TO_COME_ALPHA = 0.6f

/**
 * A tap in time with the singing mustn't open the study sheet when an ad or a change of
 * song interrupts the clock. Holding the line still opens it. A gap has no words to study.
 */
@Composable
private fun Modifier.lineTaps(text: String, onSeek: (() -> Unit)?, onStudy: () -> Unit, syncing: Boolean): Modifier {
    val seekLabel = if (syncing) R.string.lyrics_sync_line else R.string.lyrics_jump
    if (text.isBlank()) return onSeek?.let { clickable(onClickLabel = stringResource(seekLabel), onClick = it) } ?: this
    val tap = onSeek ?: onStudy.takeUnless { syncing }
    return combinedClickable(
        onClickLabel = if (tap == null) null else stringResource(if (onSeek != null) seekLabel else R.string.lyrics_study_line),
        onClick = tap ?: {},
        onLongClickLabel = stringResource(R.string.lyrics_study_line),
        onLongClick = onStudy
    )
}

/**
 * A line's words: as set, in kana or Latin letters [instead], under chords, with readings, lit word by
 * word while [sung], or plain.
 */
@Composable
private fun LineWords(
    text: String,
    instead: String?,
    words: List<TimedWord>,
    timeMs: Long,
    nextMs: Long?,
    chords: LineChords?,
    sung: Following?,
    help: LineHelp?,
    style: TextStyle
) {
    val reading = help?.reading
    val ruby = help?.rubyFor(text, chords)
    val readingScale = help?.readingScale ?: READING_SCALE
    // Shown in kana or Latin letters, those are worked out from its reading.
    if (instead != null && reading != null) {
        LineInstead(LyricLine(timeMs, text), instead, nextMs, chords, reading.parts, style)
    } else if (chords != null && !chords.isEmpty) {
        // Chords sit over the letters they're played on, above the readings when those show too.
        ChordedLine(LyricLine(timeMs, text, words), nextMs, chords, sung, style, ruby, readingScale)
    } else if (ruby != null) {
        RubyLine(ruby, style, readingScale)
    } else if (sung != null && words.isNotEmpty()) {
        SungWords(words, sung, style)
    } else {
        // A gap with no words, e.g. a solo, is a note rather than an empty line.
        SongLineText(text = text.ifBlank { "♪" }, style = style, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** A line's [text] as it's drawn, in [style]: in kana or Latin letters [instead], spaced out for the readings over it, or as it is, a gap as a note. */
private fun drawnLine(text: String, instead: String?, help: LineHelp?, chords: LineChords?, style: TextStyle): FitLine =
    if (instead != null) FitLine.Plain(AnnotatedString(instead), style)
    else help?.rubyFor(text, chords)?.let { FitLine.Spaced(it, help.readingScale, style) } ?: FitLine.Plain(AnnotatedString(text.ifBlank { "♪" }), style)

/** The readings over a line's [text], as switched on. Under [chords], only those that spell its own letters, or they'd sit over the wrong ones. */
private fun LineHelp.rubyFor(text: String, chords: LineChords?): List<Ruby>? =
    reading?.parts?.takeIf { readings && it.any { part -> part.reading != null } && (chords == null || chords.isEmpty || it.joinToString("") { part -> part.text } == text) }

/** A [line] shown in kana or Latin letters [instead], read as [parts]: its chords move with the words they're over. */
@Composable
private fun LineInstead(line: LyricLine, instead: String, nextMs: Long?, chords: LineChords?, parts: List<Ruby>, style: TextStyle) {
    val moved = chords?.takeUnless { it.isEmpty }?.let { ChordSheets.onto(it, line.text, instead, parts) }
    // No readings go over them, so how big those would be doesn't matter.
    if (moved != null) ChordedLine(LyricLine(line.timeMs, instead), nextMs, moved, null, style, null, READING_SCALE)
    else SongLineText(instead, style = style, color = MaterialTheme.colorScheme.onSurface)
}

/** What helps read a line, under it: its Latin letters, and its translation, as switched on. */
@Composable
private fun LineHelps(help: LineHelp?, instead: String?, style: TextStyle, look: WordsLook) {
    val small = MaterialTheme.typography.bodyLarge.copy(fontSize = style.fontSize * 0.62f, lineHeight = style.lineHeight * 0.62f, textAlign = style.textAlign)
    // Shown in them already, they'd say it twice.
    if (help?.romanized == true) help.latin?.takeIf { it.isNotBlank() && it != instead }?.let {
        SongLineText(it, style = rememberFittingStyle(it, small), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    help?.translation?.let {
        val translated = MaterialTheme.typography.bodyLarge.copy(fontSize = TRANSLATION_SIZE * help.translationScale * look.translation, lineHeight = TRANSLATION_LINE * help.translationScale * look.translation, textAlign = style.textAlign)
        SongLineText(it, style = rememberFittingStyle(it, translated), color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp))
    }
}

private fun alignment(centered: Boolean) = if (centered) TextAlign.Center else TextAlign.Unspecified

/**
 * What [at] makes of where the song is while [following] it; null while not following. Looked at
 * again only when [changesAt] says it changes: the place in the song, after the one it's handed,
 * where it next does, or null when it never does again. [of] is what those two go by, e.g. the
 * lines: when it changes, they're asked afresh.
 */
@Composable
internal fun <T> rememberWhilePlaying(following: Following?, of: Any?, changesAt: (Long) -> Long?, at: (Long) -> T): T? =
    following?.let { whilePlaying(it, of, changesAt, at).value }

/**
 * [rememberWhilePlaying] as a state, for what's only drawn from it: read where it's drawn, a change
 * draws that again and nothing is composed again.
 */
@Composable
internal fun <T> whilePlaying(following: Following, of: Any?, changesAt: (Long) -> Long?, at: (Long) -> T): State<T> {
    val latest by rememberUpdatedState(at)
    val change by rememberUpdatedState(changesAt)
    val clock = following.clock
    fun now() = latest(clock.positionAt(SystemClock.elapsedRealtime()))
    return produceFreshState({ at(clock.positionAt(SystemClock.elapsedRealtime())) }, clock, of) {
        // The screen can take a while to start this, and the song plays on meanwhile.
        value = now()
        while (true) {
            delay(clock.untilMs(SystemClock.elapsedRealtime()) { change(it) } ?: break)
            value = now()
        }
    }
}

/**
 * As [androidx.compose.runtime.produceState], but made afresh when [keys] change, from [initial]: the composition they change in
 * reads what's made for them, never what was made for the ones before, such as a line of the song
 * before, which the next song may not have.
 */
@Composable
internal fun <T> produceFreshState(initial: () -> T, vararg keys: Any?, producer: suspend MutableState<T>.() -> Unit): State<T> {
    val state = remember(*keys) { mutableStateOf(initial()) }
    LaunchedEffect(state) { state.producer() }
    return state
}

/**
 * Where the song is when the player starts following a clock, then at each whole second. The slider
 * keeps the milliseconds from the app's clock so it does not move back when a seek is confirmed.
 */
@Composable
internal fun rememberPlayerPosition(following: Following): Long =
    whilePlaying(following, null, { it - it % SECOND_MS + SECOND_MS }) { it }.value

/** A second, the step the player's clock and slider move in. */
private const val SECOND_MS = 1_000L

/** How often a song's place moves on screen: more often would only draw the screen again for nothing. */
internal const val POSITION_STEP_MS = 100L

/** [words], the first [sung] lit and the rest dim. */
@Composable
private fun sungText(words: List<TimedWord>, sung: Int): AnnotatedString {
    val color = MaterialTheme.colorScheme.onSurface
    return buildAnnotatedString {
        words.forEachIndexed { index, word -> withStyle(SpanStyle(color = if (index < sung) color else color.copy(alpha = UNSUNG_ALPHA))) { append(word.text) } }
    }
}

/** The line being sung, timed word by word: each word lights as it's sung. */
@Composable
private fun SungWords(words: List<TimedWord>, following: Following, style: TextStyle) {
    val sung by whilePlaying(following, words, { at -> SyncedLyrics.nextAfter(words.map { it.timeMs }, at) }) { SyncedLyrics.wordsSungBy(words, it) }
    SongLineText(sungText(words, sung), style = style)
}

/** How bright the words of the line being sung are before they're sung. */
private const val UNSUNG_ALPHA = 0.45f

/** The chords shown over a line, by name, for tests to see what's drawn. */
internal val ChordsShown = SemanticsPropertyKey<List<String>>("ChordsShown")

/** Which of a line's chords is lit as it's played, by its place among them, -1 for none, for tests to see what's drawn. */
internal val ChordLit = SemanticsPropertyKey<Int>("ChordLit")

/**
 * A line with its chords: those played before it on a row of their own, then its words with each
 * chord over the letter it's played on. While it's sung, a line timed word by word lights its
 * words as they're sung, and the chord being played.
 */
@Composable
internal fun ChordedLine(line: LyricLine, nextMs: Long?, chords: LineChords, following: Following?, style: TextStyle, ruby: List<Ruby>?, readingScale: Float) {
    val chordStyle = style.copy(fontSize = style.fontSize * CHORD_SCALE, lineHeight = style.lineHeight * CHORD_SCALE, color = MaterialTheme.colorScheme.primary)
    if (chords.before.isNotEmpty()) Text(chords.before.joinToString("   "), style = chordStyle)
    val text = line.text.ifBlank { "♪" }
    if (chords.over.isEmpty()) {
        if (ruby != null) RubyLine(ruby, style, readingScale) else SongLineText(text, style = style, color = MaterialTheme.colorScheme.onSurface)
        return
    }
    // Only words timed one by one say when a chord's played closely enough to light it.
    // A word sung or a chord played is all that changes it.
    val chordTimes = remember(line, chords.over, nextMs) { if (line.words.isEmpty()) emptyList() else ChordSheets.timesOf(line, chords.over, nextMs) }
    val changes = remember(line.words, chordTimes) { line.words.map { it.timeMs } + chordTimes }
    val now = rememberWhilePlaying(following.takeIf { line.words.isNotEmpty() }, changes, { SyncedLyrics.nextAfter(changes, it) }) {
        ChordSheets.playing(chordTimes, it) to SyncedLyrics.wordsSungBy(line.words, it)
    }
    // Read only where it's drawn, so a new chord played just draws it again.
    val playing = remember { mutableIntStateOf(-1) }
    playing.intValue = now?.first ?: -1
    val over = readingStyle(style, readingScale).copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val written = remember(ruby, style, over, measurer, density, text) { ruby?.let { rubyText(it, measurer.spacing(style, over, density)) } ?: AnnotatedString(text) }
    val shown = chordedWords(line, text, written, ruby, now?.second)
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    SongLineText(
        shown,
        // Room over each row of the words for the chords played on it, and the readings.
        style = style.copy(lineHeight = LocalDensity.current.stacked(style, listOfNotNull(chordStyle, over.takeIf { ruby != null })), lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Bottom, LineHeightStyle.Trim.None)),
        color = MaterialTheme.colorScheme.onSurface,
        onTextLayout = { layout = it },
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                this[ChordsShown] = chords.over.map { it.name }
                this[ChordLit] = playing.intValue
                if (ruby != null) this[ReadingsShown] = ruby.mapNotNull { it.reading }
            }
            // Laid out once for the words as laid out, not again each frame the line's sung.
            .drawWithCache {
                val labels = chords.over.map { measurer.measure(it.name, chordStyle) }
                val places = layout?.let { chordPlaces(chords.over, labels.map { label -> label.size.width.toFloat() }, it, size.width, chordStyle.fontSize.toPx() / 3) }.orEmpty()
                val readings = readingsOver(ruby, layout, over, measurer, readingFloor(style, readingScale))
                // The readings sit just over the words, under the chords.
                val below = rowHeight(chordStyle)
                onDrawBehind {
                    val now = playing.intValue
                    places.forEachIndexed { index, place -> drawText(labels[index], color = if (now >= 0 && index != now) dim else chordStyle.color, topLeft = place) }
                    readings.forEach { drawText(it.label, topLeft = Offset(it.left, it.top + below + it.drop)) }
                }
            }
    )
}

/** A chorded line's words as [written], with readings [ruby] or not: the first [sung] lit while it's sung. */
@Composable
private fun chordedWords(line: LyricLine, text: String, written: AnnotatedString, ruby: List<Ruby>?, sung: Int?): AnnotatedString {
    val lit = sung ?: return written
    return when {
        // Words lit as sung, with the readings' spacing kept when the words are the same letters.
        ruby != null && line.words.joinToString("") { it.text } == text -> {
            val litTo = line.words.take(lit).sumOf { it.text.length }
            buildAnnotatedString {
                append(written)
                addStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurface.copy(alpha = UNSUNG_ALPHA)), litTo, written.length)
            }
        }
        // Words that don't spell the line's own letters would put the chords and readings over the wrong ones.
        ruby != null -> written
        else -> sungText(line.words, lit)
    }
}

/**
 * Where each chord's name goes over [words]: over its letter, on the row it's on, moved right past
 * the one before so none overlap, and back left from the edge, the ones before it with it, to fit.
 */
internal fun chordPlaces(chords: List<Chord>, widths: List<Float>, words: TextLayoutResult, width: Float, gap: Float): List<Offset> {
    val rows = chords.map { words.getLineForOffset(it.at.coerceIn(0, words.layoutInput.text.length)) }
    val natural = chords.map { words.getHorizontalPosition(it.at.coerceIn(0, words.layoutInput.text.length), usePrimaryDirection = true) }
    val xs = spreadChords(natural, rows, widths, width, gap)
    return xs.mapIndexed { index, x -> Offset(x, words.getLineTop(rows[index])) }
}

/**
 * Where each chord's name starts, from the [natural] spot over its letter: on its [rows], moved right
 * past the one before so none overlap, and back left from the [width]'s edge, the ones before it with it.
 * A row with too many chords for its width shrinks the [gap] between them, so the first ones aren't
 * left stacked on the edge.
 */
internal fun spreadChords(natural: List<Float>, rows: List<Int>, widths: List<Float>, width: Float, gap: Float): List<Float> {
    val gaps = rows.indices.groupBy { rows[it] }.mapValues { (_, on) ->
        minOf(gap, ((width - on.sumOf { widths[it].toDouble() }.toFloat()) / (on.size - 1).coerceAtLeast(1)).coerceAtLeast(0f))
    }
    val xs = natural.toMutableList()
    for (index in 1 until xs.size) if (rows[index] == rows[index - 1]) xs[index] = maxOf(xs[index], xs[index - 1] + widths[index - 1] + gaps.getValue(rows[index]))
    for (index in xs.indices.reversed()) {
        val limit = if (index + 1 < xs.size && rows[index + 1] == rows[index]) xs[index + 1] - gaps.getValue(rows[index]) else width
        xs[index] = minOf(xs[index], limit - widths[index]).coerceAtLeast(0f)
    }
    return xs
}

/** How big chords are beside the words. */
private const val CHORD_SCALE = 0.55f

/** The readings drawn over a line's kanji, for tests to see; screen readers read the words as written. */
internal val ReadingsShown = SemanticsPropertyKey<List<String>>("ReadingsShown")

/** Each reading as it's drawn over a line, for tests to see where. */
internal val ReadingsDrawn = SemanticsPropertyKey<List<DrawnReading>>("ReadingsDrawn")

/**
 * A reading as drawn: its [label], from [left] across, over [row] of the words, whose top is [top]; and [drop] down from the top of the
 * band over the row, as a reading made smaller sits at the band's bottom, by its letters.
 */
internal data class DrawnReading(val label: TextLayoutResult, val left: Float, val top: Float, val row: Int, val drop: Float = 0f) {
    val right: Float get() = left + label.size.width
}

/**
 * A line with each piece's reading over it, in small type, the way furigana sit over kanji. The
 * line is laid out once, as a whole, rather than a piece at a time, so a screen of them shows at
 * once, and each reading is drawn over where its piece landed. Its rows are moved apart to make
 * room for the readings, only over those that have some.
 */
@Composable
internal fun RubyLine(
    parts: List<Ruby>,
    style: TextStyle,
    scale: Float = READING_SCALE,
    color: Color = MaterialTheme.colorScheme.onSurface,
    readingColor: Color = MaterialTheme.colorScheme.onSurfaceVariant
) {
    val over = readingStyle(style, scale).copy(color = readingColor)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val text = remember(parts, style, over, measurer, density) { rubyText(parts, measurer.spacing(style, over, density)) }
    val room = density.rowHeight(over)
    val placer = remember(parts, over, style, scale, measurer) { ReadingsPlacer(parts, over, readingFloor(style, scale), measurer) }
    // The words as laid out: read only as they're laid out, drawn and told to tests, so a line laid out again isn't composed again.
    var words by remember { mutableStateOf<TextLayoutResult?>(null) }
    SongLineText(
        text,
        style = style,
        color = color,
        onTextLayout = { words = it },
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                this[ReadingsShown] = parts.mapNotNull { it.reading }
                words?.let { this[ReadingsDrawn] = placer.over(it) }
            }
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                val shifts = words?.let { rowShifts(placer.over(it).rows(), it.lineCount, room) }
                layout(placeable.width, placeable.height + (shifts?.lastOrNull() ?: room).roundToInt()) { placeable.place(0, 0) }
            }
            .drawWithCache {
                val now = words
                val readings = now?.let(placer::over).orEmpty()
                val shifts = now?.let { rowShifts(readings.rows(), it.lineCount, room) }
                onDrawWithContent {
                    if (now == null || shifts == null) return@onDrawWithContent drawContent()
                    // Each row of the words where it's moved to, under its readings.
                    for (row in 0 until now.lineCount) {
                        translate(top = shifts[row]) { clipRect(top = now.getLineTop(row), bottom = now.getLineBottom(row)) { this@onDrawWithContent.drawContent() } }
                    }
                    readings.forEach { drawText(it.label, topLeft = Offset(it.left, it.top + shifts[it.row] - room + it.drop)) }
                }
            }
    )
}

/** Where the readings of [parts] go over their words, worked out once for each time the words are laid out, and kept for drawing them. */
private class ReadingsPlacer(private val parts: List<Ruby>, private val over: TextStyle, private val floor: TextUnit, private val measurer: TextMeasurer) {
    private var words: TextLayoutResult? = null
    private var placed: List<DrawnReading> = emptyList()

    fun over(words: TextLayoutResult): List<DrawnReading> {
        if (words !== this.words) {
            placed = drawnReadings(parts, words, over, measurer, floor)
            this.words = words
        }
        return placed
    }
}

/** The rows these readings are over. */
private fun List<DrawnReading>.rows(): Set<Int> = mapTo(mutableSetOf()) { it.row }

/** The smallest readings over words in [style] are made: as big as they are over the words at the smallest the words are made, 8 sp. */
internal fun readingFloor(style: TextStyle, scale: Float): TextUnit = (minOf(style.fontSize.value, SMALLEST_FITTED.value) * scale).sp

/**
 * How far down each of [rows] is moved, [room] over each for its readings: always over the first, so a line stays where it is as its
 * readings come; over any other only when it's one of those [read].
 */
internal fun rowShifts(read: Set<Int>, rows: Int, room: Float): List<Float> {
    var shift = 0f
    return List(rows) { row ->
        if (row == 0 || row in read) shift += room
        shift
    }
}

/**
 * This style for [text]: Japanese told to be Japanese, which Android then breaks between phrases,
 * at their spaces, rather than inside a word, and draws with Japan's shapes of kanji. Korean told to
 * be Korean and broken by phrase, which keeps its spaced words whole from Android 16, where it's
 * otherwise broken between any two syllables. On older releases [SongLineText] supplies the breaks.
 */
internal fun TextStyle.writing(text: String): TextStyle = when {
    text.any(Readings::isKana) -> copy(localeList = LocaleList("ja"), lineBreak = LineBreak.Heading)
    text.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HANGUL } ->
        copy(localeList = LocaleList("ko"), lineBreak = lineBreak.copy(wordBreak = LineBreak.WordBreak.Phrase))
    else -> this
}

/**
 * A line height for [words] that's as tall as a row of them with a row of each of [over] on top, as
 * drawn. At a big font, Android grows big text less than small, so each row's height is taken as
 * drawn on its own, and the sum is said as a part of the words' size: given in sp, Compose would grow
 * it with the words' size again, and the words would sit far under their chords and readings.
 */
internal fun Density.stacked(words: TextStyle, over: List<TextStyle>): TextUnit =
    ((over + words).sumOf { rowHeight(it).toDouble() } / words.fontSize.toPx()).toFloat().em

/**
 * How tall Compose draws a row of [style], in px. At a big font it grows a line height in sp as much
 * as the font size, which is less than the line height alone would grow by.
 */
internal fun Density.rowHeight(style: TextStyle): Float = style.lineHeight.value / style.fontSize.value * style.fontSize.toPx()

/** The small type of readings over words in [style], [scale] times as big. */
internal fun readingStyle(style: TextStyle, scale: Float) =
    style.copy(fontSize = style.fontSize * scale, lineHeight = style.fontSize * (scale + READING_GAP), fontWeight = FontWeight.Medium)

/**
 * [parts] as one line, a piece whose reading is wider than it spaced out to make room for it, by the [spacing] between its letters, in
 * ems, that makes it as wide as its reading.
 */
internal fun rubyText(parts: List<Ruby>, spacing: (piece: String, reading: String) -> Float): AnnotatedString = buildAnnotatedString {
    parts.forEach { part ->
        val each = part.reading?.takeIf { part.text.isNotEmpty() }?.let { spacing(part.text, it) } ?: 0f
        if (each > 0f) withStyle(SpanStyle(letterSpacing = each.em)) { append(part.text) } else append(part.text)
    }
}

/**
 * The spacing between a piece's letters in [style], in ems, that makes it as wide as its reading in [over], each as drawn. Measured, not
 * told by how many letters each has: at a big font, Android grows small type more than big, so a reading comes out wider beside its
 * piece than its size alone says, and would run into the next piece's.
 */
internal fun TextMeasurer.spacing(style: TextStyle, over: TextStyle, density: Density): (String, String) -> Float {
    val size = with(density) { style.fontSize.toPx() }
    return { piece, reading -> (measure(reading, over).size.width - measure(piece, style).size.width).toFloat() / spacedLetters(piece) / size }
}

/** How many letters [text] has as Android spaces them out: a kanji outside the first plane, or with a variant chosen, is one. */
internal fun spacedLetters(text: String): Int {
    val each = BreakIterator.getCharacterInstance().apply { setText(text) }
    var count = 0
    while (each.next() != BreakIterator.DONE) count++
    return count
}

/** The readings of [parts] over [words] as [drawnReadings] draws them; none for a line without readings, or before it's laid out. */
private fun readingsOver(parts: List<Ruby>?, words: TextLayoutResult?, over: TextStyle, measurer: TextMeasurer, floor: TextUnit): List<DrawnReading> =
    if (parts == null || words == null) emptyList() else drawnReadings(parts, words, over, measurer, floor)

/**
 * Each reading over [words], as it's drawn: centred over its own piece, which is spaced out to be as wide. Each has its room on its row:
 * its piece, and halfway over what's between it and the pieces with readings beside it; it's moved within that to stay in the line, and
 * so still covers the middle of its piece; and it's made smaller, alone, where it's wider than that, down to [floor]. Android 15 on leaves
 * a piece's spacing off at a row's start and end, so there a piece is a little narrower than its reading; and a row can break inside a
 * piece at the smallest the words get. Only where that leaves less room than the reading at [floor] is it made smaller still. One made smaller
 * sits on the line a full one's letters would, just over its own.
 */
internal fun drawnReadings(parts: List<Ruby>, words: TextLayoutResult, over: TextStyle, measurer: TextMeasurer, floor: TextUnit): List<DrawnReading> {
    val width = words.size.width.toFloat()
    return readingPlaces(parts, words, over, measurer).groupBy { it.row }.values.flatMap { measurer.rowOfReadings(it.sortedBy { place -> place.left }, over, floor, width) }
}

/** [places], one row's readings from left to right, each fitted into its room on the row and placed in it. */
internal fun TextMeasurer.rowOfReadings(places: List<ReadingPlace>, over: TextStyle, floor: TextUnit, width: Float): List<DrawnReading> {
    // A piece ends where the next starts, at the latest: Android 15 on draws a row's first piece narrower than it's spaced.
    val ends = places.indices.map { if (it == places.lastIndex) places[it].right else minOf(places[it].right, places[it + 1].left) }
    return places.mapIndexed { i, place ->
        val from = if (i == 0) 0f else (ends[i - 1] + place.left) / 2
        val to = if (i == places.lastIndex) width else (ends[i] + places[i + 1].left) / 2
        val full = measure(place.reading, over)
        val label = fitted(place.reading, over, to - from, floor.value).let { if (it.size.width > to - from) fitted(place.reading, over, to - from, SMALLEST_READING) else it }
        val wide = label.size.width.toFloat()
        val left = ((place.left + ends[i]) / 2 - wide / 2).coerceIn(from, maxOf(from, to - wide))
        // On the line a full one's letters sit on, just over its own.
        DrawnReading(label, left, place.top, place.row, full.firstBaseline - label.firstBaseline)
    }
}

/** [text] in [style], made smaller until it's no wider than [room], down to [smallest] sp, its line height with it. */
private fun TextMeasurer.fitted(text: String, style: TextStyle, room: Float, smallest: Float): TextLayoutResult {
    var label = measure(text, style)
    var size = style.fontSize.value
    while (label.size.width > room && size > smallest) {
        size = maxOf(smallest, size * room / label.size.width)
        label = measure(text, style.copy(fontSize = size.sp, lineHeight = style.lineHeight * (size / style.fontSize.value)))
    }
    return label
}

/** The smallest a reading is made, in sp, where even at the smallest it's meant to be it's wider than its room. */
private const val SMALLEST_READING = 1f

/** A [reading] to draw over its piece, which spans [left] to [right] on its [row], whose top is [top]. */
internal data class ReadingPlace(val reading: String, val left: Float, val right: Float, val top: Float, val row: Int = 0) {
    val center: Float get() = (left + right) / 2
}

/**
 * Where each reading goes over [words], with readings in [over]: over its piece. A piece a row breaks inside has its reading broken too:
 * a reading in kana as much as fits over the piece on each row, one in Latin letters in whole words by each row's share of the piece; the
 * rest over the piece on its last row.
 */
internal fun readingPlaces(parts: List<Ruby>, words: TextLayoutResult, over: TextStyle, measurer: TextMeasurer): List<ReadingPlace> {
    val length = words.layoutInput.text.length
    var start = 0
    return parts.flatMap { part ->
        val from = start
        start += part.text.length
        val reading = part.reading
        if (reading == null || part.text.isEmpty() || start > length) emptyList() else measurer.pieceRows(part.text, reading, from, words, over)
    }
}

/** [piece], from [from] in [words], read as [reading]: a place for its reading on each row it's on. */
private fun TextMeasurer.pieceRows(piece: String, reading: String, from: Int, words: TextLayoutResult, over: TextStyle): List<ReadingPlace> {
    val style = words.layoutInput.style
    val end = from + piece.length
    // The room its spacing makes for each letter, as rubyText spaces it.
    val each = (measure(reading, over).size.width - measure(piece, style).size.width).coerceAtLeast(0) / spacedLetters(piece).toFloat()
    val last = words.getLineForOffset(end - 1)
    var rest = reading
    return (words.getLineForOffset(from)..last).mapNotNull { row ->
        val on = maxOf(from, words.getLineStart(row)) until minOf(end, words.getLineEnd(row))
        if (on.isEmpty() || rest.isEmpty()) return@mapNotNull null
        val written = piece.substring(on.first - from, on.last + 1 - from)
        val (left, right) = extent(words, on, row, if (each > 0f) measure(written, style).size.width + each * spacedLetters(written) else 0f)
        val shown = when {
            row == last -> rest
            reading.any(Readings::isKana) -> rest.take(fitting(rest, over, right - left))
            // In Latin letters a line's reading is mostly narrower than it, and would all fit its first row: each row gets its share.
            else -> rest.take(wordsTo(rest, reading.length * (on.last + 1 - from) / piece.length.toFloat() - (reading.length - rest.length)))
        }
        // The space a reading in Latin letters breaks at starts no row.
        rest = rest.drop(shown.length).trimStart()
        ReadingPlace(shown, left, right, words.getLineTop(row), row).takeIf { shown.isNotEmpty() }
    }
}

/**
 * How much of [reading], in Latin letters, goes over a row: up to the end of its word that ends nearest [at] letters in, so no word is cut
 * in two; or none of it, where that's nearer. A word goes over the row with more of the line under it.
 */
internal fun wordsTo(reading: String, at: Float): Int =
    ((1 until reading.length).filter { reading[it].isWhitespace() && !reading[it - 1].isWhitespace() } + reading.length + 0).minBy { abs(it - at) }

/**
 * Where the letters [on] a [row] of [words] are drawn across, [spaced] wide with their spacing. Left to right it's measured, not taken
 * from where Android says each letter is, as Android 15 on leaves a spaced letter's room after it out of its box. With any right to left,
 * as a Hebrew or Arabic card's whole line read in Latin letters is, its first letter isn't at its left, and each letter's box holds its
 * spacing on every Android: the piece is its letters' boxes, from the leftmost to the rightmost.
 */
private fun extent(words: TextLayoutResult, on: IntRange, row: Int, spaced: Float): Pair<Float, Float> {
    if (on.any { words.getBidiRunDirection(it) == ResolvedTextDirection.Rtl }) {
        val boxes = on.map(words::getBoundingBox)
        return boxes.minOf { it.left } to boxes.maxOf { it.right }
    }
    val first = words.getBoundingBox(on.first)
    val last = words.getBoundingBox(on.last)
    return first.left to minOf(maxOf(last.right, first.left + spaced), words.getLineRight(row))
}

/** How much of [reading], from its start, fits [room] in [style]: at least its first letter, and never leaving a small kana to start the rest. */
internal fun TextMeasurer.fitting(reading: String, style: TextStyle, room: Float): Int {
    val each = BreakIterator.getCharacterInstance().apply { setText(reading) }
    val ends = generateSequence { each.next().takeIf { it != BreakIterator.DONE } }.toList()
    var at = ends.indexOfLast { measure(reading.substring(0, it), style).size.width <= room }.coerceAtLeast(0)
    while (at > 0 && ends[at] < reading.length && reading[ends[at]] in CLINGING) at--
    return ends[at]
}

/** Kana that go with the one before them, never starting a row's reading: small ones and the long mark. */
private const val CLINGING = "ぁぃぅぇぉっゃゅょゎゕゖァィゥェォッャュョヮヵヶー"

/** How big readings are beside the words they're over, to start with; and as big as they can be made. */
internal const val READING_SCALE = 0.45f
internal const val MAX_READING_SCALE = 0.8f

/** Keep the smallest readings at their usual readable size. */
internal const val MIN_READING_SCALE = READING_SCALE

/** The largest the words can be, beside how they start. The slider reads 100% here. */
internal const val MAX_WORDS_SCALE = 3f

/** The smallest words stay at three fifths of their starting size, labeled 1% on the slider. */
internal const val MIN_WORDS_SCALE = 0.6f

/** How big a line's translation starts under the words in the lyrics, and the room it takes. */
/** How big the words are, how far apart their lines, how wide they run and how much bigger their translation. */
internal data class WordsLook(val size: TextUnit, val gap: Dp, val width: Dp, val translation: Float = 1f) {
    companion object {
        // No wider than about as many letters to a row as on a phone held upright, on its side or on a tablet too.
        private val PHONE = WordsLook(26.sp, 16.dp, 600.dp)
        // Read from across a room, but still with the lines before and after the one being sung.
        private val TV = WordsLook(34.sp, 20.dp, 700.dp, translation = 1.3f)

        fun on(phone: Phone) = if (phone == Phone.TV) TV else PHONE
    }
}

private const val WORDS_ROWS = 1.2f

private val TRANSLATION_SIZE = 14.sp
private val TRANSLATION_LINE = 20.sp

/** The room between a row's readings and the words under them, beside the words' size. */
internal const val READING_GAP = 0.05f

/**
 * [parts] of a line as the study sheet lays them out: items no row may end inside, each the parts, or pieces of them, it shows side by side.
 * A row ends only where the line breaker may end one, as the lines are fitted, each grapheme whole, and a part with a reading over it is never
 * cut. Two more are kept together: what no row of Japanese starts with, as ー, a small kana, 々 or …, with what's before it, and Korean, which
 * wraps by word.
 */
internal fun studyItems(parts: List<Ruby>): List<List<Ruby>> {
    val line = parts.joinToString("") { it.text }
    val ends = rowEnds(line)
    val items = mutableListOf<MutableList<Ruby>>()
    var start = 0
    parts.forEach { part ->
        val end = start + part.text.length
        val cuts = if (part.reading == null) ends.filter { it in start + 1 until end }.sorted() else emptyList()
        (listOf(start) + cuts).zip(cuts + end).forEach { (from, to) ->
            val piece = part.copy(text = line.substring(from, to))
            if (from in ends) items += mutableListOf(piece) else items.last() += piece
        }
        start = end
    }
    return items
}

/** Where a row of [line] may end in the study sheet: where the line breaker may end one, between graphemes, but for [keptTogether]. */
private fun rowEnds(line: String): Set<Int> {
    val graphemes = BreakIterator.getCharacterInstance().apply { setText(line) }
    return lineBreaks(line).filterTo(HashSet()) { at -> graphemes.isBoundary(at) && !keptTogether(line, at) }
}

private fun keptTogether(line: String, at: Int) =
    at in 1 until line.length && (startsNoRow(line, at) || korean(Character.codePointBefore(line, at)) && korean(line.codePointAt(at)))

/**
 * Whether what's at [at] in [line] is what no row of Japanese starts with, kept with what's before it. Only the first of a run of one mark is, or the
 * first two of an ellipsis, as it's written in pairs: a long mark sung long, ーーーーー, then wraps rather than making the line smaller.
 */
internal fun startsNoRow(line: String, at: Int): Boolean {
    val mark = line.codePointAt(at)
    val kind = UCharacter.getIntPropertyValue(mark, UProperty.LINE_BREAK)
    var run = 0
    var before = at
    while (before > 0 && Character.codePointBefore(line, before) == mark) {
        run++
        before -= Character.charCount(mark)
    }
    return kind in NO_ROW_START && run < if (kind == UCharacter.LineBreak.INSEPARABLE) 2 else 1
}

private fun korean(code: Int) = Character.UnicodeScript.of(code) == Character.UnicodeScript.HANGUL

/**
 * The line breaker's classes of what no row of Japanese starts with, though it may start one loosely: ー and small kana of every width and
 * block, the repeat and middle marks and the wave dash, as 々, ・ and 〜, and ellipses.
 */
private val NO_ROW_START = setOf(UCharacter.LineBreak.CONDITIONAL_JAPANESE_STARTER, UCharacter.LineBreak.NONSTARTER, UCharacter.LineBreak.INSEPARABLE)

/**
 * One line, open to study: what helps read it, its words to tap for their meaning and, signed in, examples, and what can be
 * done with it: signed in, explained by ChatGPT; while the words follow a music
 * app, played over and over; and kept for later.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun LineSheet(index: Int, state: UiState, actions: ScreenActions, onDismiss: () -> Unit) {
    val text = shownWordLines(state).getOrNull(index) ?: return
    val learning = state.learning
    val reading = learning.lines.getOrNull(index)
    // Japanese loads its dictionary the first time, a moment better spent away from the screen. Until then, and
    // when the line is written again while open, no word is a link: one read for the line before would look up a word it isn't.
    val words by produceFreshState({ emptyList<Word>() }, text, learning.script) { value = withContext(Dispatchers.Default) { Readings.words(text, learning.script) } }
    // Each word read as it shows over the line, once UtaTen or ChatGPT put a reading right.
    val shownWords = remember(words, reading) { reading?.let { Readings.asShown(words, it.parts) } ?: words }
    // A word whose reading is being marked wrong, and the flag to give the remote back to.
    var markingWrong by remember { mutableStateOf<Word?>(null) }
    val flag = remember { RemoteTarget() }
    val saved = state.savedLine(text)
    // The line's readings over it, when there are any to show.
    val parts = reading?.parts?.takeIf { parts -> parts.any { it.reading != null } }
    // On a TV, a word link that goes away should leave the remote on the line's first tool. If the link stays,
    // as when the reading over another word changes, the remote stays where it is.
    var onAWord by remember { mutableStateOf(false) }
    // The remote was on a word when the words changed, and hasn't landed since. It outlasts the change: another one
    // that comes before the frame that lands it finds the remote already off the word, and still has to land it.
    var landing by remember { mutableStateOf(false) }
    // The remote on one of the line's tools. If it got there before the frame that lands it, it's where the user put
    // it, and landing would pull it back to the first tool.
    var onATool by remember { mutableStateOf(false) }
    val tools = remember { FocusRequester() }
    val wasOnAWord = remember(words, parts) { state.phone == Phone.TV && onAWord }
    val hasWords = words.isNotEmpty()
    DisposableEffect(words, parts) {
        if (wasOnAWord) landing = true
        onDispose { }
    }
    // Opened, the card starts on the first of its words, as it's for them. They're read away from the screen, so the remote can
    // come first, as Japanese loads its dictionary or the phone is busy, and land on the line's first tool, all there is then.
    // Once the words are first there it goes to them, unless a key pressed in the card has moved it since. Only the first time: the
    // line written again while open leaves the remote on the first tool, as above.
    val firstWord = remember { FocusRequester() }
    var keyed by remember { mutableStateOf(false) }
    // The keys pressed since the card opened. One held from before, as the Select held to open it, goes on into the card as it's
    // let go: it does nothing here, or letting go would press what the remote landed on, the first word or Repeat this line.
    val pressedHere = remember { mutableSetOf<Key>() }
    var wordsCame by remember { mutableStateOf(false) }
    LaunchedEffect(hasWords) {
        if (!hasWords || wordsCame) return@LaunchedEffect
        wordsCame = true
        if (keyed || !onATool) return@LaunchedEffect
        // Once the words' links are laid out to take it.
        withFrameNanos { }
        firstWord.requestFocus()
    }
    LaunchedEffect(words, parts) {
        if (!landing) return@LaunchedEffect
        // A rewrite leaves no links until its new words are read. Otherwise let the links lay out before checking focus.
        if (hasWords) withFrameNanos { }
        if ((!hasWords || !onAWord) && !onATool) tools.requestFocus()
        landing = false
    }
    // Open all the way, so one back closes it rather than lowering it halfway first.
    ScreenSheet(onDismiss) {
        // Scrolled, so a long explanation is read to its end.
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .onPreviewKeyEvent {
                    val down = it.type == KeyEventType.KeyDown
                    if (down && it.nativeKeyEvent.repeatCount == 0) {
                        keyed = true
                        pressedHere += it.key
                    }
                    if (down) it.key !in pressedHere else !pressedHere.remove(it.key)
                }
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp)
        ) {
            // The line, once: each of its words underlined, to tap for its meaning, with its readings
            // over the kanji, as in the lyrics.
            Box(modifier = Modifier.onFocusChanged { onAWord = it.hasFocus }.focusRequester(firstWord).focusGroup()) {
                if (parts != null) {
                    LineRoom(Modifier, Alignment.TopStart) { TappableRubyLine(parts, shownWords, state.word?.word, learning.readingScale) { actions.onLookUpWord(it, index) } }
                } else {
                    TappableLine(text.ifBlank { "♪" }, words, state.word?.word) { actions.onLookUpWord(it, index) }
                }
            }
            reading?.latin(learning.romajiTyped)?.takeIf { it.isNotBlank() && it != reading.reading }?.let { FittedText(it, MaterialTheme.typography.bodyLarge, MaterialTheme.colorScheme.onSurfaceVariant) }
            learning.translations.getOrNull(index)?.let { FittedText(it, MaterialTheme.typography.bodyLarge, MaterialTheme.colorScheme.primary) }
            val signedIn = state.chatGpt.email != null
            AnimatedContent(targetState = state.word, transitionSpec = { fade() }, label = "word") { meaning ->
                if (meaning != null) {
                    val examples = learning.examples?.takeIf { it.word == meaning.word && it.index == index }?.asking
                    WordCard(
                        meaning, examples, canFindExamples = signedIn, romajiTyped = learning.romajiTyped,
                        // Offered only when the box takes it: a word and a reading, in a song with a title and an artist.
                        onWrongReading = { markingWrong = meaning.word }
                            .takeIf { state.lyricsFor?.let { ReadingReport.takes(it, meaning.word, meaning.word.shown(learning.romajiTyped)) } == true },
                        flag = flag
                    ) { actions.onFindExamples(index) }
                }
            }
            val explanation = learning.explanation?.takeIf { it.index == index }
            // What can be done with the line, side by side, wrapping as they need: signed in, explained
            // by ChatGPT, until it is; played again; and kept.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp).onFocusChanged { onATool = it.hasFocus }.focusRequester(tools).focusGroup()) {
                if (signedIn && (explanation == null || explanation.mayAskAgain)) {
                    LineAction(R.string.lyrics_explain_line, R.drawable.ic_info) { actions.onExplainLine(index) }
                }
                // Only a music app the words follow, and that can be moved, can play a line again.
                if (state.following?.let { it.canSeek && it.timingKnown } == true && state.lyricLines.getOrNull(index)?.heard == true) {
                    val repeating = state.repeating == index
                    LineAction(
                        if (repeating) R.string.lyrics_stop_repeating else R.string.lyrics_repeat_line, R.drawable.ic_repeat_one, selected = repeating,
                        onClick = if (repeating) actions.onStopRepeating else ({ actions.onRepeatLine(index) })
                    )
                }
                LineAction(
                    if (saved != null) R.string.lyrics_line_saved else R.string.lyrics_save_line, if (saved != null) R.drawable.ic_bookmark_added else R.drawable.ic_bookmark,
                    selected = saved != null
                ) { actions.onToggleSavedLine(index) }
                if (saved != null && !saved.timed && saved.line == null) {
                    val cue = state.lyricLines.getOrNull(index)
                    if (cue != null && cue.heard) {
                        LineAction(R.string.lyrics_use_line_time, R.drawable.ic_timer) {
                            actions.onUseLineTime(saved, index, cue)
                            onDismiss()
                        }
                    }
                }
            }
            if (explanation != null) {
                // Used up for now, it says so; failed, it can be asked again from its button.
                if (!explanation.failed) ExplanationCard(explanation)
                if (explanation.failed) Text(stringResource(R.string.lyrics_explain_failed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                // Explained, more can be asked about it.
                if (explanation.done) LineQuestions(index, state.wordLines, learning, actions)
            }
        }
    }
    markingWrong?.let { word ->
        WrongReadingDialog(word, word.shown(learning.romajiTyped), state.report, onSend = { right -> actions.onReportReading(word, index, right) }, opener = flag, onDismiss = {
            markingWrong = null
            actions.onCloseReport()
        })
    }
}

/** Something to do with a line, as a chip; [selected] while it's done, like a line kept. */
@Composable
private fun LineAction(@StringRes label: Int, @DrawableRes icon: Int, selected: Boolean = false, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(stringResource(label)) },
        leadingIcon = { AppIcon(icon, contentDescription = null, modifier = Modifier.size(18.dp)) }
    )
}

/**
 * [text] with each of [words] a link, found in it in order, so it reads as written, marks and all,
 * and wraps as text does. The word looked up stands out.
 */
@Composable
private fun TappableLine(text: String, words: List<Word>, picked: Word?, onPick: (Word) -> Unit) {
    val highlight = MaterialTheme.colorScheme.primaryContainer
    val onHighlight = MaterialTheme.colorScheme.onPrimaryContainer
    val focused = remoteOnAWord()
    val line = buildAnnotatedString {
        append(text)
        var from = 0
        words.forEach { word ->
            val at = text.indexOf(word.text, from).takeIf { it >= 0 } ?: return@forEach
            addLink(wordLink(word, word == picked, SpanStyle(background = highlight, color = onHighlight), focused, onPick), at, at + word.text.length)
            from = at + word.text.length
        }
    }
    // As wide as the line is laid out, so one with a word wider than that is made smaller to keep the word whole.
    LineRoom(Modifier, Alignment.TopStart) {
        SongLineText(line, style = rememberFittingStyle(text, MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold).writing(text)), modifier = Modifier.testTag(STUDY_LINE_TAG))
    }
}

/** [text] in [style], or smaller where a word of it is wider than the width it's laid out in, so the word is whole. */
@Composable
private fun FittedText(text: String, style: TextStyle, color: Color) {
    LineRoom(Modifier, Alignment.TopStart) { SongLineText(text, style = rememberFittingStyle(text, style), color = color) }
}

/** [word] as a link to its meaning: underlined, or standing out in [highlight] once [picked]; in [focused] while the remote's on it. */
private fun wordLink(word: Word, picked: Boolean, highlight: SpanStyle, focused: SpanStyle, onPick: (Word) -> Unit) =
    LinkAnnotation.Clickable(word.text, TextLinkStyles(if (picked) highlight else SpanStyle(textDecoration = TextDecoration.Underline), focusedStyle = focused)) { onPick(word) }

/** How a word shows the remote is on it. A link draws no focus ring of its own, so without this nothing did. */
@Composable
private fun remoteOnAWord() = SpanStyle(background = MaterialTheme.colorScheme.primary, color = MaterialTheme.colorScheme.onPrimary)

/**
 * [parts] of a line with their readings over them, wrapping as the lyrics do, the letters of each of
 * [words] a link to it. The word looked up stands out.
 */
@Composable
private fun TappableRubyLine(parts: List<Ruby>, words: List<Word>, picked: Word?, scale: Float, onPick: (Word) -> Unit) {
    val text = parts.joinToString("") { it.text }
    // Where in the line each word starts and ends.
    val spans = buildList {
        var from = 0
        words.forEach { word ->
            val at = text.indexOf(word.text, from).takeIf { it >= 0 } ?: return@forEach
            add(Triple(at, at + word.text.length, word))
            from = at + word.text.length
        }
    }
    val highlight = SpanStyle(background = MaterialTheme.colorScheme.primaryContainer, color = MaterialTheme.colorScheme.onPrimaryContainer)
    val focused = remoteOnAWord()
    val items = remember(parts) { studyItems(parts) }
    // Sized so the widest item fits a row of the sheet with its readings, rather than being squeezed; one too wide even at the smallest size is cut
    // where a line breaker may break it, see cut.
    val fit = rememberStudyFit(items, MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold), scale)
    StudyRows(fit.items, fit.style, scale, Modifier.testTag(STUDY_LINE_TAG)) { start, piece ->
        val end = start + piece.text.length
        // Each word the piece has letters of a link to it, over just those, as a piece can hold two words, or start with a quote.
        buildAnnotatedString {
            append(piece.text)
            spans.forEach { (from, to, word) ->
                val shared = maxOf(from, start) until minOf(to, end)
                if (!shared.isEmpty()) addLink(wordLink(word, word == picked, highlight, focused, onPick), shared.first - start, shared.last + 1 - start)
            }
        }
    }
}

/**
 * A line's [items] as the study sheet lays them out in [style]: side by side, each flowing onto the next row whole, each piece of one with its
 * reading over it, [scale] times its size, in the order the bidi algorithm reads each row. A piece is drawn as [shown] makes it from where it
 * starts in the line.
 */
@Composable
internal fun StudyRows(items: List<List<Ruby>>, style: TextStyle, scale: Float, modifier: Modifier, shown: (Int, Ruby) -> AnnotatedString) {
    val over = readingStyle(style, scale)
    val rightToLeftApp = LocalLayoutDirection.current == LayoutDirection.Rtl
    val line = remember(items, rightToLeftApp) { bidiLine(items, rightToLeftApp) }
    val measurer = rememberTextMeasurer()
    val space = remember(measurer, style) { measurer.spaceInLine(style) }
    // Arabic or Hebrew words in the line read right to left, as they would in one Text of it.
    BidiRows(line, space, modifier) { piece ->
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (piece.reading != null) Text(piece.reading, style = over, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(shown(piece.start, Ruby(piece.text, piece.reading)), style = style.copy(textDirection = piece.direction))
        }
    }
}

/**
 * A word tapped: how it reads, and what it means once found; then, signed in, sentences using it
 * the same way, once asked for.
 */
@Composable
internal fun WordCard(
    meaning: WordMeaning,
    examples: Asking<List<Example>>?,
    canFindExamples: Boolean,
    romajiTyped: Boolean = false,
    onWrongReading: (() -> Unit)? = null,
    flag: RemoteTarget? = null,
    onFindExamples: () -> Unit
) {
    val word = meaning.word
    val shown = word.shown(romajiTyped)
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row {
                // What doesn't fit goes on the next line, rather than squeezed a letter a line.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.weight(1f).align(Alignment.CenterVertically)) {
                    Text(word.text, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.alignByBaseline())
                    // Romaji as said and as typed, where they're spelled otherwise: sensee and sensei.
                    shown.forEach {
                        Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.alignByBaseline())
                    }
                }
                if (onWrongReading != null && shown.isNotEmpty()) ReadingFlag(onWrongReading, flag)
            }
            // The lyric keeps its old spelling; the card says how it's written today.
            word.modern?.let { Text(stringResource(R.string.lyrics_word_modern, it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (meaning.looking) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            } else if (meaning.failed) {
                Text(stringResource(R.string.lyrics_word_failed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            } else if (meaning.meaning != null) {
                meaning.type?.let { Text(it, style = MaterialTheme.typography.labelLarge, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Text(meaning.meaning, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
                if (canFindExamples && (examples == null || examples.failed)) {
                    Row(modifier = Modifier.padding(top = 4.dp)) { LineAction(R.string.lyrics_examples, R.drawable.ic_language, onClick = onFindExamples) }
                }
                examples?.let { Examples(it) }
            } else {
                Text(stringResource(R.string.lyrics_word_unknown), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** A flag in the card's corner for the reading the word shows. */
@Composable
@NonRestartableComposable
private fun ReadingFlag(onWrongReading: () -> Unit, flag: RemoteTarget?) {
    IconButton(
        onClick = onWrongReading,
        // Put the icon's edge where the card's words end.
        modifier = Modifier.offset(x = 12.dp, y = (-8).dp).then(if (flag == null) Modifier else flag.modifier)
    ) {
        AppIcon(R.drawable.ic_flag, contentDescription = stringResource(R.string.reading_wrong), modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Sentences using a word: on their way, each with its meaning, or that they couldn't be had. */
@Composable
private fun Examples(asking: Asking<List<Example>>) {
    if (asking.failed) {
        Text(stringResource(R.string.lyrics_examples_failed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        return
    }
    Column(modifier = Modifier.padding(top = 8.dp).animateContentSize(Motion.size), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.lyrics_examples), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        val found = asking.value
        if (found == null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
        found?.forEach { example ->
            Column {
                Text(example.sentence, style = MaterialTheme.typography.bodyLarge)
                Text(example.meaning, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * All about the song, as ChatGPT finds it, a [tab] at a time: what it means, with how hard its words
 * are and what it covers or samples, and questions about it; its words most worth learning; and its
 * artist. Songs like it are a tap away from any. Without ChatGPT, the way to sign in for it. A
 * problem with its words is reported from its corner.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
@NonRestartableComposable
private fun SongSheet(state: UiState, actions: ScreenActions, tab: SongTab, onTab: (SongTab) -> Unit, onReport: () -> Unit, onSongsLike: () -> Unit, onDismiss: () -> Unit, opener: RemoteTarget, reportButton: RemoteTarget) {
    ScreenSheet(onDismiss, opener) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(start = SONG_SHEET_MARGIN, end = SONG_SHEET_MARGIN, bottom = SONG_SHEET_MARGIN)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SongNames(state, Modifier.weight(1f))
                // Wrong words, or out of time, said where they can be put right.
                IconButton(onClick = onReport, modifier = Modifier.remoteTarget(reportButton)) { AppIcon(R.drawable.ic_feedback, contentDescription = stringResource(R.string.report_problem)) }
            }
            val above = remember { TabsAbove() }
            SongTabs(tab, onTab, above)
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().upToTabsBeside(above, tab, LocalLayoutDirection.current == LayoutDirection.Rtl)
            ) {
                if (state.chatGpt.email == null) {
                    ContinueWithChatGpt(state.chatGpt, actions, modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 16.dp))
                    return@Column
                }
                if (tab == SongTab.MEANING) SongMeaning(state, actions)
                if (tab == SongTab.WORDS) WordsToKnow(state, actions)
                if (tab == SongTab.ARTIST) AboutArtist(state, actions)
                OutlinedButton(onClick = onSongsLike, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    AppIcon(R.drawable.ic_queue_music, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.lyrics_songs_like), modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

/**
 * The sheet's tabs, each a third of the row between the sheet margins, as fixed tabs are, where every word fits its third with the room Material
 * leaves around it. At a big font in a narrow window, where one doesn't, they scroll instead ([ScrollingTabs]), rather than break a word a
 * letter a line. Fixed tabs also let the remote go from what's under them straight up to the tab at either side, which a row that scrolls
 * doesn't: it's one group to the remote, as wide as the sheet.
 */
@Composable
private fun SongTabs(tab: SongTab, onTab: (SongTab) -> Unit, above: TabsAbove) {
    val labels = SongTab.entries.map { stringResource(it.label) }
    // As Material draws a tab's word.
    val style = MaterialTheme.typography.titleSmall
    val measurer = rememberTextMeasurer()
    val words = remember(labels, style, measurer) { labels.map { measurer.measure(it, style).size.width } }
    BoxWithConstraints(Modifier.overMargins(SONG_SHEET_MARGIN)) {
        val density = LocalDensity.current
        val around = with(density) { TAB_WORD_PADDING.roundToPx() } * 2
        val third = (constraints.maxWidth - with(density) { SONG_SHEET_MARGIN.roundToPx() } * 2) / labels.size
        val fixed = words.all { it + around <= third }
        SideEffect { above.scrolls = !fixed }
        if (fixed) {
            PrimaryTabRow(selectedTabIndex = tab.ordinal, containerColor = Color.Transparent, modifier = Modifier.padding(horizontal = SONG_SHEET_MARGIN)) {
                labels.forEachIndexed { index, label -> Tab(selected = index == tab.ordinal, onClick = { onTab(SongTab.entries[index]) }, text = { Text(label) }) }
            }
        } else {
            ScrollingTabs(tab, onTab, labels, words, around, row = constraints.maxWidth, above)
        }
    }
}

/**
 * Tabs in a [row] that scrolls, out to the sheet's edges, each as wide as its word and the room [around] it, so the next word starts right
 * after; but none wider than leaves [TAB_PEEK] of the row at each side, for part of the words beside the tab shown to be in sight, so it
 * shows the row goes on. A word wider than that is made smaller to fit. The tab shown is in the middle of the row.
 */
@Composable
@NonRestartableComposable
private fun ScrollingTabs(tab: SongTab, onTab: (SongTab) -> Unit, labels: List<String>, words: List<Int>, around: Int, row: Int, above: TabsAbove) {
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    val widest = (row - with(density) { TAB_PEEK.roundToPx() } * 2).coerceAtLeast(0)
    val widths = words.map { minOf(it + around, widest) }
    val middle = with(density) { SONG_SHEET_MARGIN.roundToPx() } + widths.take(tab.ordinal).sum() + widths[tab.ordinal] / 2
    // In the middle as Material puts it when it's chosen; and again whenever the row or the tabs change width under it, as the window does
    // in split screen, which Material doesn't follow.
    LaunchedEffect(middle, scroll.viewportSize) { scroll.animateScrollTo(middle - scroll.viewportSize / 2) }
    PrimaryScrollableTabRow(
        selectedTabIndex = tab.ordinal,
        scrollState = scroll,
        containerColor = Color.Transparent,
        edgePadding = SONG_SHEET_MARGIN,
        divider = { HorizontalDivider(Modifier.padding(horizontal = SONG_SHEET_MARGIN)) },
        minTabWidth = 0.dp,
        // It reaches the screen's edges, where Android's back swipe starts: a swipe along it scrolls it, rather than closing the sheet.
        modifier = Modifier.systemGestureExclusion()
    ) {
        labels.forEachIndexed { index, label ->
            Tab(
                selected = index == tab.ordinal,
                onClick = { onTab(SongTab.entries[index]) },
                text = { Text(label, maxLines = 1, autoSize = TextAutoSize.StepBased(minFontSize = SMALLEST_FITTED, maxFontSize = LocalTextStyle.current.fontSize)) },
                modifier = Modifier.width(with(density) { widths[index].toDp() }).focusRequester(above.tabs[index])
            )
        }
    }
}

/** The song sheet's tabs, for the remote to go up to from what's under them, and whether they're in a row that scrolls. */
private class TabsAbove {
    val tabs = SongTab.entries.map { FocusRequester() }
    var scrolls = false
}

/**
 * Left and Right from what's under a row of tabs that scrolls go up to the tab at that side of the one [shown], as they go to the tab at
 * that side of fixed tabs (Issue #1521). The row that scrolls is one group to the remote, as wide as the sheet, so it's at no side of
 * anything under it. Nothing under the tabs sits beside anything else the remote can go to, so the keys have nothing else to do there.
 */
private fun Modifier.upToTabsBeside(above: TabsAbove, shown: SongTab, rtl: Boolean): Modifier = onKeyEvent { event ->
    val side = SIDE_STEPS[event.key]
    if (!above.scrolls || event.type != KeyEventType.KeyDown || side == null) return@onKeyEvent false
    // The tabs go the way the language reads, so Left is the one before in a language read left to right.
    val step = if (rtl) -side else side
    above.tabs[(shown.ordinal + step).coerceIn(0, SongTab.entries.lastIndex)].requestFocus()
    true
}

/** Which way along the tabs each side's key goes, as a language read left to right lays them out. */
private val SIDE_STEPS = mapOf(Key.DirectionLeft to -1, Key.DirectionRight to 1)

private val SONG_SHEET_MARGIN = 24.dp

/** The room Material leaves at each side of a tab's word. */
private val TAB_WORD_PADDING = 16.dp

/** How much of the row is left at each side of the widest tab, for the words of the tabs beside it, which start [TAB_WORD_PADDING] in. */
private val TAB_PEEK = 40.dp

/** The smallest words are made to fit, as the card's main button's. */
private val SMALLEST_FITTED = 8.sp

/** Out over the [margin] on each side of what holds it, to its edges, as a row that scrolls goes. */
private fun Modifier.overMargins(margin: Dp): Modifier = layout { measurable, constraints ->
    val both = margin.roundToPx() * 2
    val placeable = measurable.measure(constraints.copy(minWidth = constraints.minWidth + both, maxWidth = constraints.maxWidth + both))
    layout(placeable.width - both, placeable.height) { placeable.placeRelative(-both / 2, 0) }
}

/**
 * The song's title and its artist, read as its words are: with readings over their kanji, and in
 * Latin letters, as those are switched on, to know how to say them; and what the title means,
 * translated as the words are.
 */
@Composable
private fun SongNames(state: UiState, modifier: Modifier) {
    val song = state.lyricsFor
    val learning = state.learning
    Column(modifier) {
        SongName(song?.title.orEmpty(), learning.names.getOrNull(0), learning, MaterialTheme.typography.titleLarge)
        learning.titleMeaning?.takeIf { learning.translation }?.let {
            val style = MaterialTheme.typography.bodyMedium
            Text(it, style = style, color = MaterialTheme.colorScheme.primary, autoSize = WholeWords(style.fontSize))
        }
        song?.artist?.takeIf { it.isNotBlank() }?.let { SongName(it, learning.names.getOrNull(1), learning, MaterialTheme.typography.bodyLarge) }
    }
}

@Composable
private fun SongName(name: String, reading: LineReading?, learning: Learning, style: TextStyle) {
    val parts = reading?.parts?.takeIf { learning.readings && it.any { part -> part.reading != null } && it.joinToString("") { part -> part.text } == name }
    if (parts != null) WholeWordsRuby(parts, style, learning.readingScale) else Text(name, style = style, autoSize = WholeWords(style.fontSize))
    reading?.latin(learning.romajiTyped)?.takeIf { learning.romanized && it.isNotBlank() && it != name }?.let {
        val latin = MaterialTheme.typography.bodyMedium
        Text(it, style = latin, color = MaterialTheme.colorScheme.onSurfaceVariant, autoSize = WholeWords(latin.fontSize))
    }
}

/**
 * [parts] with their readings over them, as [RubyLine] draws them, at the size [wholeWordsSize] picks in the width there is; the readings
 * with it. A row never breaks inside a piece with a reading, which would leave its whole reading over the part on the first row; and no
 * reading is wider than a row, past which it would run over what's beside it. At the smallest size either can still happen: then the
 * piece breaks, its reading with it, and [RubyLine] draws a reading too wide for its room smaller; see [drawnReadings].
 */
@Composable
private fun WholeWordsRuby(parts: List<Ruby>, style: TextStyle, scale: Float) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints {
        val width = constraints.maxWidth
        val size = remember(parts, style, scale, width, measurer, density) {
            wholeWordsSize(
                parts.joinToString("") { it.text },
                style.fontSize,
                insideReadPieces(parts),
                fits = measurer.readingsFit(parts.mapNotNull { it.reading }, style, scale, width)
            ) {
                // Spaced out for its readings at this size, as RubyLine spaces it.
                val sized = style.copy(fontSize = it)
                measurer.measure(rubyText(parts, measurer.spacing(sized, readingStyle(sized, scale), density)), sized, constraints = Constraints(maxWidth = width))
            }
        }
        RubyLine(parts, style.copy(fontSize = size), scale)
    }
}

/** Whether each of [readings], over words in [style] made a given size and [scale] times as big as them, is no wider than [width]. */
internal fun TextMeasurer.readingsFit(readings: List<String>, style: TextStyle, scale: Float, width: Int): (TextUnit) -> Boolean =
    { size -> readings.all { measure(it, readingStyle(style.copy(fontSize = size), scale)).size.width <= width } }

/** Where in the line [parts] make a row can't break: inside a piece with a reading, between its first character and its last. */
internal fun insideReadPieces(parts: List<Ruby>): Set<Int> {
    var start = 0
    return buildSet {
        for (part in parts) {
            if (part.reading != null) addAll(start + 1 until start + part.text.length)
            start += part.text.length
        }
    }
}

/**
 * The size for [text], as big as it's set, [largest], but smaller, down to [SMALLEST_FITTED], where its lines break inside a word at that
 * size as [layout] lays it out, as Android's text does only with a word too wide for a line on its own, or at a place [kept] whole; or
 * where what else is drawn with it [fits] only at a smaller size. At the smallest, a word still too wide wraps.
 */
internal fun wholeWordsSize(text: String, largest: TextUnit, kept: Set<Int>, fits: (TextUnit) -> Boolean, layout: (TextUnit) -> TextLayoutResult): TextUnit {
    val breaks = BreakIterator.getLineInstance().apply { setText(text) }
    return wholeWordsSize(largest.value, SMALLEST_FITTED.value) { size ->
        val laidOut = layout(size.sp)
        (0 until laidOut.lineCount - 1).map(laidOut::getLineEnd).any { !breaks.isBoundary(it) || it in kept } || !fits(size.sp)
    }.sp
}

/**
 * What ChatGPT says the whole song is about, as it writes it; or that the plan's used up, or it
 * couldn't, with a way to ask again. Then what it covers or samples, and questions about it.
 */
@Composable
private fun SongMeaning(state: UiState, actions: ScreenActions) {
    val explanation = state.learning.songExplanation
    val facts = state.learning.songFacts
    if (explanation?.failed != true) {
        ExplanationCard(explanation ?: LineExplanation(MainViewModel.SONG)) { SheetView(sheet(it)) }
    }
    if (explanation?.failed == true) {
        Text(stringResource(R.string.lyrics_song_meaning_failed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
    if (explanation?.mayAskAgain == true) {
        OutlinedButton(onClick = actions.onExplainSong, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.retry_button)) }
    }
    // The song it covers and those it samples, each a tap from opening.
    facts?.original?.let { SongsNamed(R.string.song_original, listOf(it), actions) }
    facts?.samples?.takeIf { it.isNotEmpty() }?.let { SongsNamed(R.string.song_samples, it, actions) }
    // Explained, more can be asked about it.
    if (explanation?.done == true) {
        Questions(state.learning.songQuestions, R.string.lyrics_ask_song, key = state.lyricsFor, onAsk = actions.onAskAboutSong)
    }
}

/**
 * The song's words most worth learning before listening, as ChatGPT picks them, each with how it
 * reads and what it means there, to save and practise like a line.
 */
@Composable
private fun WordsToKnow(state: UiState, actions: ScreenActions) {
    // Not asked for yet, they show as being found.
    val asking = state.learning.wordsToKnow ?: Asking()
    val found = asking.value
    val song = state.lyricsFor
    when {
        asking.failed -> {
            Text(stringResource(R.string.lyrics_words_to_know_failed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = actions.onFindWordsToKnow, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.retry_button)) }
        }
        found == null -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
        else -> found.forEach { word ->
            val saved = state.savedLines.any { it.text == word.word && it.title == song?.title && it.artist == song.artist }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(word.word, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        word.reading?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    Text(word.meaning, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }
                IconButton(onClick = { actions.onToggleSavedWord(word) }) {
                    val (icon, label) = if (saved) R.drawable.ic_bookmark_added to R.string.lyrics_word_saved else R.drawable.ic_bookmark to R.string.lyrics_save_word
                    AppIcon(icon, contentDescription = stringResource(label, word.word))
                }
            }
        }
    }
}

/** Who the song's artist is, as ChatGPT writes it from the web; or that it couldn't, with a way to ask again. */
@Composable
private fun AboutArtist(state: UiState, actions: ScreenActions) {
    // Not asked for yet, it shows as being written.
    val about = state.learning.artist ?: LineExplanation(MainViewModel.SONG)
    Text(state.lyricsFor?.artist.orEmpty(), style = MaterialTheme.typography.titleMedium)
    if (about.failed) {
        Text(stringResource(R.string.lyrics_about_artist_failed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    } else {
        ExplanationCard(about) { SheetView(sheet(it)) }
    }
    if (about.mayAskAgain) {
        OutlinedButton(onClick = actions.onAboutArtist, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.retry_button)) }
    }
}

/** Songs named by ChatGPT under [label], each a tap from opening it. */
@Composable
private fun SongsNamed(@StringRes label: Int, songs: List<Pair<String, String>>, actions: ScreenActions) {
    Column(modifier = Modifier.padding(top = 8.dp)) {
        Text(stringResource(label), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        songs.forEach { (title, artist) ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable { actions.onOpenNamedSong(title, artist) }.padding(vertical = 8.dp)
            ) {
                AppIcon(R.drawable.ic_music_note, contentDescription = null, modifier = Modifier.size(20.dp))
                Column(modifier = Modifier.padding(start = 12.dp)) {
                    Text(title, style = MaterialTheme.typography.bodyLarge)
                    Text(artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/**
 * The questions asked about line [index] of [lines] with their answers, and a field to ask another, kept for which
 * line it is, so what's typed in it stays when lines before it go, as another copy times the words.
 */
@Composable
private fun LineQuestions(index: Int, lines: List<String>, learning: Learning, actions: ScreenActions) {
    val line = lineKeys(lines).getOrNull(index)
    Questions(learning.questions.takeIf { learning.questionsAbout == index }.orEmpty(), R.string.lyrics_ask_line, key = line) { actions.onAskAboutLine(index, it) }
}

/** [questions] asked, with their answers, and a field, [hint], to ask another about what [key] is. */
@Composable
private fun Questions(questions: List<LineQuestion>, @StringRes hint: Int, key: Any?, onAsk: (String) -> Unit) {
    questions.forEach { asked ->
        Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.padding(top = 8.dp)) {
            Text(asked.question, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            when {
                asked.limitReached -> Text(stringResource(R.string.chatgpt_limit_reached), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                asked.failed -> Text(stringResource(R.string.lyrics_ask_failed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                asked.answer.isEmpty() -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                else -> Text(plainText(asked.answer), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    var question by rememberSaveable(key) { mutableStateOf("") }
    val send = {
        onAsk(question)
        question = ""
    }
    val asking = questions.lastOrNull()?.writing == true
    OutlinedTextField(
        value = question,
        onValueChange = { question = it },
        placeholder = { Text(stringResource(hint)) },
        trailingIcon = {
            IconButton(onClick = send, enabled = question.isNotBlank() && !asking) {
                AppIcon(R.drawable.ic_send, contentDescription = stringResource(R.string.lyrics_ask_send))
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { if (question.isNotBlank() && !asking) send() }),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
    )
}

/** What ChatGPT says a line means, as it writes it, or that the plan's used up for now. [content] shows what it's written so far. */
@Composable
private fun ExplanationCard(explanation: LineExplanation, content: @Composable (String) -> Unit = { ExplanationParts(it, LINE_PARTS) }) {
    val openWebPage = rememberWebOpener()
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(modifier = Modifier.padding(16.dp).animateContentSize(Motion.size), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when {
                explanation.limitReached -> {
                    Text(stringResource(R.string.chatgpt_limit_reached), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { openWebPage(ChatGpt.USAGE_URL) }, modifier = Modifier.align(Alignment.End)) {
                        Text(stringResource(R.string.chatgpt_manage_usage))
                    }
                }
                explanation.text.isEmpty() -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                else -> content(explanation.text)
            }
        }
    }
}

/** An explanation's parts, each under its label, in [labels]' order; a part left empty isn't shown. */
@Composable
private fun ExplanationParts(text: String, labels: List<Int>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        explanationParts(text).forEachIndexed { index, part ->
            if (part.isEmpty()) return@forEachIndexed
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                labels.getOrNull(index)?.let { Text(stringResource(it), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
                Text(part, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** What a line's explanation says, in order: what it means in the song, then about its language. */
private val LINE_PARTS = listOf(R.string.explanation_in_song, R.string.explanation_language)

/**
 * A song's or an artist's [sheet] in one go: the facts as a table, what's said, the mood as chips,
 * the key line under a bar, then the best known work with its year. Each only when there is some.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SheetView(sheet: Sheet) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (sheet.facts.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                sheet.facts.forEach { (label, value) ->
                    Row {
                        // A fact's name in a column of its own, or over its value at a big font, never broken to fit 110 dp.
                        LeadAndWords(lead = { LabelText(label, style = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant), modifier = Modifier.widthIn(min = 110.dp)) }, gap = 0.dp, top = true) {
                            Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
        if (sheet.text.isNotEmpty()) Text(sheet.text, style = MaterialTheme.typography.bodyMedium)
        if (sheet.mood.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                sheet.mood.forEach {
                    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                        Text(it, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                    }
                }
            }
        }
        sheet.quote?.let { quote ->
            Row(modifier = Modifier.height(IntrinsicSize.Min)) {
                Box(Modifier.width(3.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp)))
                Column(modifier = Modifier.padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(quote, style = MaterialTheme.typography.bodyLarge, fontStyle = FontStyle.Italic)
                    sheet.means?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
        if (sheet.known.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                sheet.known.forEach { (name, year) ->
                    Row(modifier = Modifier.fillMaxWidth()) {
                        LabelAndValue(label = { LabelText(name, style = MaterialTheme.typography.bodyMedium) }, modifier = Modifier.weight(1f)) {
                            Text(year, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

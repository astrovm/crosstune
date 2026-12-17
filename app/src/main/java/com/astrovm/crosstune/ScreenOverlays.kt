package com.astrovm.crosstune

import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.relocation.bringIntoView
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.geometry.Rect
import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.dp
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/*
 * A dialog or a sheet is a window of its own, which Crosstune can only open from an activity. The
 * cover over another app, on a TV or over a phone's app that only plays in front, is a window of a
 * service's, with none: there, and on a TV anywhere, they're drawn inside the screen instead, over
 * what's under them, where the remote can reach them, and where Back puts them away.
 */

/** What's drawn over the screen, the last on top; null where dialogs and sheets are windows. */
private val LocalOverlays = staticCompositionLocalOf<Overlays?> { null }

/** How the sheet drawn inside the screen that this is in is put away, once, however many ways it is; null in a sheet that's a window. */
private val LocalSheetPutAway = staticCompositionLocalOf<(() -> Unit)?> { null }

/** What puts away the [ScreenSheet] this is in, given as [onDismiss], for a button in it that ends it, like a Save. */
@Composable
internal fun sheetPutAway(onDismiss: () -> Unit): () -> Unit = LocalSheetPutAway.current ?: onDismiss

/** Whether a sheet drawn inside the screen is dragged as Material's own is: by touch, rather than on a TV's remote. */
private val LocalSheetsDrag = staticCompositionLocalOf { false }

/**
 * What's drawn over a screen, the last on top. As the last is put away, [putAway] is told whether it had
 * an opener of its own to give the remote back to, and says whether it gave the remote somewhere itself.
 */
internal class Overlays(private val putAway: (own: Boolean) -> Boolean) {
    val screen = RemoteTarget()
    val shown = mutableStateListOf<Overlay>()

    /**
     * What each sheet that drags does once a finger's press is done: [lifted], or held as long as half a long press. One
     * going out is put away then.
     */
    val presses = mutableListOf<(finger: PointerId, lifted: Boolean) -> Unit>()

    /** [finger]'s press is done: the sheets are told, before anything under it sees it. */
    fun pressed(finger: PointerId, lifted: Boolean) = presses.toList().forEach { it(finger, lifted) }

    /** Whether a dialog or sheet is shown now, rather than as of the last recomposition. */
    val any get() = shown.isNotEmpty()

    /** Where the remote belongs when a button inside the top sheet has gone away. */
    val top: RemoteTarget
        get() {
            val overlay = shown.lastOrNull() ?: return screen
            return overlay.focus
        }

    /** [overlay] put away: the remote goes back to its opener, unless the last one, with none of its own, was given somewhere. */
    fun gone(overlay: Overlay) {
        // A screen can close with its sheet. Its opener has gone too, so let the screen underneath take the remote.
        val own = overlay.opener !== screen && overlay.opener.attached
        if (shown.isEmpty() && putAway(own)) return
        if (!overlay.opener.requestFocus()) top.requestFocus()
    }
}

/** Room for dialogs and sheets over a screen, kept where [putAway] can say where the remote goes as the last goes. */
@Composable
internal fun rememberOverlays(putAway: (own: Boolean) -> Boolean) = remember { Overlays(putAway) }

/**
 * Each finger's press, any finger of a gesture, told to the sheets once it's done, before anything under it sees that. A
 * sheet going out is put away then, before the press ends on what it's on: a tap on what opens a sheet opens it, and isn't
 * undone by a put away that comes once the sheet is out of sight. A press is done at its lift, or once it's held half as
 * long as a long press, so a long press, which acts with the finger still down, comes after the put away too. A touch
 * Android takes back, the edge swipe of a Back gesture, is taken long before that, and ends already marked consumed: it
 * is no press, and that Back is then the sheet's.
 */
private suspend fun PointerInputScope.tellsTheSheets(overlays: Overlays) = awaitPointerEventScope {
    val holding = viewConfiguration.longPressTimeoutMillis / 2
    // Fingers down whose press isn't yet told as held, with when each came down.
    val held = mutableMapOf<PointerId, Long>()
    var now = 0L
    while (true) {
        // The finger held longest is the next whose press may be done before it's lifted.
        val first = held.minByOrNull { it.value }
        if (first != null && first.value + holding <= now) {
            held -= first.key
            overlays.pressed(first.key, lifted = false)
            continue
        }
        // Waited for only while there's time left: Compose's wait for no time at all can throw as an event comes.
        val event = if (first == null) {
            awaitPointerEvent(PointerEventPass.Initial)
        } else {
            withTimeoutOrNull(first.value + holding - now) { awaitPointerEvent(PointerEventPass.Initial) }
        }
        if (event == null) {
            now = first?.value?.plus(holding) ?: now
        } else {
            event.changes.fastForEach { change ->
                now = change.uptimeMillis
                if (change.pressed && !change.previousPressed) held[change.id] = change.uptimeMillis
                if (change.previousPressed && !change.pressed) {
                    held -= change.id
                    if (!change.isConsumed) overlays.pressed(change.id, lifted = true)
                }
            }
        }
    }
}

/** One dialog or sheet shown, and what to give the remote back to when it's put away. */
internal class Overlay(val content: State<@Composable () -> Unit>, val opener: RemoteTarget) {
    val focus = RemoteTarget()
}

/** Whether this is drawn in an activity's window, over which a dialog or sheet can open a window of its own. */
@Composable
internal fun inAnActivity(): Boolean = LocalContext.current is Activity

/**
 * Draws [content], the screen, with room over it in [overlays] for [ScreenAlert]s and [ScreenSheet]s, where [inside]. Where
 * [touch], its sheets have the handle and the drag down that Material's have in a window of their own.
 */
@Composable
internal fun WithOverlays(inside: Boolean, overlays: Overlays, touch: Boolean, content: @Composable () -> Unit) {
    if (!inside) return content()
    CompositionLocalProvider(LocalOverlays provides overlays, LocalSheetsDrag provides touch) {
        // Seen above the screen and its sheets alike, so a tap that lands beside a sheet going out still reaches what it's on.
        Box(if (touch) Modifier.pointerInput(overlays) { tellsTheSheets(overlays) } else Modifier) {
            Box(Modifier.remoteTarget(overlays.screen).focusGroup()) { content() }
            overlays.shown.forEach { key(it) { OverlayFrame(it) } }
        }
    }
}

@Composable
private fun OverlayFrame(overlay: Overlay) {
    var focused by remember { mutableStateOf(false) }
    // With a remote, it starts in the first thing in it, unless something in it has already taken that.
    LaunchedEffect(Unit) {
        withFrameNanos {}
        if (!focused) overlay.focus.requestFocus()
    }
    Box(
        Modifier
            .fillMaxSize()
            // Over the keyboard, as the window it stands in for is.
            .imePadding()
            // Said to be a dialog, as the window it stands in for is.
            .semantics { dialog() }
            .onFocusChanged { focused = it.hasFocus }
            .remoteTarget(overlay.focus)
            .keepsTheRemote()
    ) { overlay.content.value() }
}

/**
 * The remote stays in what this is on, as what's under it is out of reach, until Back. Only moves it
 * makes are stopped: a focus asked for, as of what's opened from it, or given back, goes through.
 */
internal fun Modifier.keepsTheRemote(): Modifier = focusProperties {
    onExit = { if (requestedFocusDirection in MOVES) cancelFocusChange() }
}.focusGroup()

private val MOVES = setOf(FocusDirection.Up, FocusDirection.Down, FocusDirection.Left, FocusDirection.Right, FocusDirection.Next, FocusDirection.Previous)

/** Shows [content] in [overlays] for as long as this is in the composition. */
@Composable
@NonRestartableComposable
private fun InOverlay(overlays: Overlays, opener: RemoteTarget?, content: @Composable () -> Unit) {
    val latest = rememberUpdatedState(content)
    val touch = LocalSheetsDrag.current
    val input = LocalInputModeManager.current
    DisposableEffect(overlays) {
        val overlay = Overlay(latest, opener ?: overlays.top)
        overlays.shown.add(overlay)
        // Once it's gone, the remote goes back to what opened it, before what gives it somewhere else once it's gone,
        // like the song picker, which so has the last word. Gone with the screen it was over, when it's that that put it away.
        onDispose {
            overlays.shown.remove(overlay)
            // After a tap on the cover, focusing the screen would open the keyboard in its first text field.
            if (!touch || input.inputMode == InputMode.Keyboard) overlays.gone(overlay)
        }
    }
}

/**
 * An [AlertDialog], or on a TV its place in the screen, which gives the remote back to [opener], what opened it, once it's put away.
 * Its [text] scrolls, so its last line can be reached where a big font or a small screen leaves it no room.
 */
@Composable
internal fun ScreenAlert(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    opener: RemoteTarget? = null
) {
    val overlays = LocalOverlays.current
    if (overlays == null) {
        val scrolled: (@Composable () -> Unit)? = text?.let { { Column(Modifier.verticalScroll(rememberScrollState())) { it() } } }
        AlertDialog(onDismissRequest = onDismissRequest, confirmButton = confirmButton, dismissButton = dismissButton, icon = icon, title = title, text = scrolled)
    } else {
        InOverlay(overlays, opener) { InlineAlert(onDismissRequest, confirmButton, dismissButton, icon, title, text) }
    }
}

/** A [ModalBottomSheet], or on a TV its place in the screen, which gives the remote back to [opener] once it's put away. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
@NonRestartableComposable
internal fun ScreenSheet(onDismiss: () -> Unit, opener: RemoteTarget? = null, content: @Composable ColumnScope.() -> Unit) {
    val overlays = LocalOverlays.current
    if (overlays == null) {
        // Open all the way, so one back closes it rather than lowering it halfway first. Kept clear of the
        // status bar by hand: Material's own pads its top by however much of it the sheet is under, so one
        // about as tall as the screen grew as it was dragged up, which moved it again, and it shook.
        ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberBottomSheetState(SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)), modifier = Modifier.statusBarsPadding(), content = content)
    } else {
        val drags = LocalSheetsDrag.current
        InOverlay(overlays, opener) { InlineSheet(onDismiss, overlays, drags, content) }
    }
}

/**
 * An [AlertDialog] drawn in the screen. Its [text] scrolls on its own, so its buttons stay in sight over a
 * long one. While the keyboard is up, the whole of it scrolls instead, which keeps a field typed in in
 * sight as the room shrinks: given the room left over the keyboard first, the buttons took it all, and a
 * field shrank to nothing (Issue #1530). The whole of it scrolls with the keyboard down too, held to the
 * room it has: a scroll put on as the room shrinks has no size to go by yet, so it didn't follow the field
 * where a keyboard came up in one step, or what the remote started on in a dialog opened over it.
 */
@Composable
private fun InlineAlert(
    onDismiss: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)?,
    icon: (@Composable () -> Unit)?,
    title: (@Composable () -> Unit)?,
    text: (@Composable () -> Unit)?
) {
    BackHandler(onBack = onDismiss)
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val whole = rememberScrollState()
    val own = rememberScrollState()
    BoxWithConstraints(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
        Scrim(onDismiss, closeLabel = null, taps = true) { 1f }
        // The room in the Surface, inside its padding.
        val room = maxHeight - 48.dp
        Surface(
            shape = AlertDialogDefaults.shape,
            color = AlertDialogDefaults.containerColor,
            tonalElevation = AlertDialogDefaults.TonalElevation,
            modifier = Modifier.padding(24.dp).widthIn(min = 280.dp, max = 560.dp)
        ) {
            Column(modifier = Modifier.verticalScroll(whole).then(if (typing) Modifier else Modifier.heightIn(max = room)).padding(24.dp)) {
                icon?.let {
                    Box(Modifier.align(Alignment.CenterHorizontally).padding(bottom = 16.dp)) {
                        CompositionLocalProvider(LocalContentColor provides AlertDialogDefaults.iconContentColor) { it() }
                    }
                }
                title?.let {
                    Box(Modifier.align(if (icon != null) Alignment.CenterHorizontally else Alignment.Start).padding(bottom = 16.dp)) {
                        CompositionLocalProvider(LocalContentColor provides AlertDialogDefaults.titleContentColor) {
                            ProvideTextStyle(MaterialTheme.typography.headlineSmall) { it() }
                        }
                    }
                }
                // Last to give room, so the buttons stay in sight over a long list; the same nodes either way, so
                // what has the remote keeps it as the keyboard comes and goes.
                text?.let {
                    Box(Modifier.then(if (typing) Modifier else Modifier.weight(1f, fill = false)).padding(bottom = 24.dp)) {
                        Column(Modifier.then(if (typing) Modifier else Modifier.verticalScroll(own)).then(KeepsInSight(typing))) {
                            CompositionLocalProvider(LocalContentColor provides AlertDialogDefaults.textContentColor) {
                                ProvideTextStyle(MaterialTheme.typography.bodyMedium) { it() }
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.align(Alignment.End)) {
                    dismissButton?.invoke()
                    confirmButton()
                }
            }
        }
    }
}

/**
 * Keeps in sight what in an [InlineAlert]'s text has the remote, as the field it moved to, as the keyboard
 * comes or goes, [typing]. As it comes, the text stops scrolling on its own and the whole dialog scrolls from its top,
 * which put a field under a long text out of sight, and Compose only keeps in sight what was in sight before the room
 * shrank (Issue #1530).
 */
private data class KeepsInSight(private val typing: Boolean) : ModifierNodeElement<KeepsInSightNode>() {
    override fun create() = KeepsInSightNode()

    override fun update(node: KeepsInSightNode) = node.again()
}

private class KeepsInSightNode : Modifier.Node(), BringIntoViewModifierNode, FocusEventModifierNode, LayoutAwareModifierNode {
    // What in the text was brought into view, as the field the remote moved to, in the text's own terms, asked for
    // as it's needed, as a field grows as it takes the remote. Its cursor, brought into view after, overlaps it and
    // leaves the whole field kept; another field, as in a focus group where focus stays in the text, replaces it.
    private var shown: (() -> Rect?)? = null
    private var focused = false
    // Whether to show it again once the text is placed anew, for the keyboard come or gone, with what scrolls it.
    private var again = false

    override fun onFocusEvent(focusState: FocusState) {
        focused = focusState.hasFocus
        // Told again and again while it has it, and after the field asked to be shown.
        if (!focused) shown = null
    }

    override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) {
        val here = here@{
            // None once it's gone, as when a child with its own bounds leaves before the next takes its place.
            if (!childCoordinates.isAttached) return@here null
            val rect = boundsProvider() ?: return@here null
            Rect(requireLayoutCoordinates().localPositionOf(childCoordinates, rect.topLeft), rect.size)
        }
        val kept = shown?.invoke()
        if (kept == null || here()?.overlaps(kept) == false) shown = here
        bringIntoView(here)
    }

    /** The keyboard come or gone: what was last brought into view is shown again once the text is placed anew. */
    fun again() {
        again = true
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        if (!again) return
        again = false
        val field = shown ?: return
        if (focused) coroutineScope.launch { bringIntoView(field) }
    }
}

/**
 * A sheet rising from the bottom over what's under it, which a tap beside it, or Back, puts away. Where it
 * [drags], as Material's sheet does in a window of its own, it has its handle, and follows a finger down, from
 * anywhere on it that isn't a scroll, or from the top of what scrolls in it, and is put away once let go far enough
 * down or flicked. A touch Android takes back, as it does the one it hands to a gesture, sends it back up instead.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InlineSheet(onDismiss: () -> Unit, overlays: Overlays, drags: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val scope = rememberCoroutineScope()
    val pull = remember(scope) { SheetPull(scope) }
    val dismiss by rememberUpdatedState(onDismiss)
    // Every way of putting it away goes through the pull, which puts it away once: a Back while it goes out puts it away
    // then, and its getting out of sight after that is not a second put away.
    val putAway = remember(pull) { { pull.putAway { dismiss() } } }
    BackHandler(onBack = putAway)
    if (drags) {
        DisposableEffect(pull) {
            val pressed = { finger: PointerId, lifted: Boolean -> pull.pressDone(finger, lifted) { dismiss() } }
            overlays.presses += pressed
            onDispose { overlays.presses -= pressed }
        }
    }
    // Material's own scrim stays at full strength while its sheet is dragged, and fades once the drag's target is out of sight.
    val scrim by animateFloatAsState(if (pull.goingOut) 0f else 1f, label = "scrim")
    val (far, flick) = with(LocalDensity.current) { SHEET_FAR.toPx() to SHEET_FLICK.toPx() }
    // Read as it is when a finger lets go, so a change of density, which moves far and flick, is taken in what's already on the screen.
    val letGo by rememberUpdatedState { velocity: Float -> pull.letGo(velocity, far, flick) { dismiss() } }
    // A group read in the order of its parts' indexes, so the scrim, which fills the screen from the top, is read after the sheet.
    Box(contentAlignment = Alignment.BottomCenter, modifier = Modifier.fillMaxSize().semantics { isTraversalGroup = true }) {
        // The label Material's own sheet gives its scrim, which says what Compose UI's does in a language of its own.
        // Once going out, a tap goes through to what's under, which the scrim would take with nothing in sight of it.
        Scrim(putAway, closeLabel = stringResource(R.string.close_sheet), taps = !pull.goingOut) { scrim }
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .statusBarsPadding()
                .padding(top = 48.dp)
                .widthIn(max = ContentMaxWidth)
                .fillMaxWidth()
                .onSizeChanged { pull.tallAs(it.height.toFloat()) }
                .offset { IntOffset(0, pull.down.roundToInt()) }
                .then(
                    if (drags) Modifier
                        .nestedScroll(remember(pull) { pull.pastTop { velocity -> letGo(velocity) } })
                        .pointerInput(pull) { followsTheTouch(pull) }
                        .pointerInput(pull) { pullsDown(pull) { velocity -> letGo(velocity) } }
                    else Modifier
                )
                .keepsTheRemote()
        ) {
            Column(modifier = Modifier.navigationBarsPadding().padding(top = if (drags) 0.dp else 24.dp)) {
                if (drags) {
                    // Material's own, dragged as its sheet is, and put away from by a screen reader as its sheet is.
                    BottomSheetDefaults.DragHandle(
                        Modifier
                            .align(Alignment.CenterHorizontally)
                            .semantics(mergeDescendants = true) { dismiss { putAway(); true } }
                    )
                }
                CompositionLocalProvider(LocalSheetPutAway provides putAway) { content() }
            }
        }
    }
}

/**
 * What a finger is doing on the sheet, seen before anything under it sees it: down, up, or taken back by Android. It
 * is how a scroll that isn't a finger's, like Page Up or a screen reader's, is told from one that is, and a touch Android
 * takes back from one that is let go: Compose gives the first as the pointer's end already marked consumed.
 */
private suspend fun PointerInputScope.followsTheTouch(pull: SheetPull) = awaitEachGesture {
    val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    pull.touchStarted()
    pull.fingerOn(first.id)
    var taken = false
    do {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        event.changes.fastForEach { if (it.pressed) pull.fingerOn(it.id) }
        if (event.changes.fastAny { it.previousPressed && !it.pressed && it.isConsumed }) taken = true
    } while (event.changes.fastAny { it.pressed })
    if (taken) pull.touchTaken() else pull.touchEnded()
}

/**
 * A pull down from anywhere on the sheet that nothing under it scrolls or takes, as Material's sheet takes one on
 * its whole surface: the sheet follows the finger, and is [letGo] at the speed it's lifted at. That speed is the
 * finger's on the screen, not on the sheet, which moves with it, and it is taken from where the finger came down to
 * where it's lifted, so a quick short pull has its speed and a finger that stops before it's lifted has none. When
 * the finger that pulls is lifted with another still down, the pull goes on with the other.
 */
private suspend fun PointerInputScope.pullsDown(pull: SheetPull, letGo: (Float) -> Unit) = awaitEachGesture {
    val first = awaitFirstDown(requireUnconsumed = false)
    val speed = VelocityTracker()
    speed.addPointerInputChange(first)
    val started = awaitVerticalTouchSlopOrCancellation(first.id) { change, over ->
        change.consume()
        speed.addPointerInputChange(change)
        pull.by(over)
    }
    if (started != null) {
        var finger = started.id
        var lifted: Boolean? = null
        while (lifted == null) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == finger }
            if (change == null || change.isConsumed) {
                lifted = false
            } else {
                speed.addPointerInputChange(change)
                if (change.pressed) {
                    pull.by(change.positionChange().y)
                    change.consume()
                } else {
                    val other = event.changes.firstOrNull { it.pressed && it.id != finger }
                    if (other == null) {
                        lifted = true
                    } else {
                        // Another finger is down: the pull is its now, and the speed is of where it is.
                        finger = other.id
                        speed.resetTracking()
                        speed.addPointerInputChange(other)
                    }
                }
            }
        }
        if (lifted) letGo(speed.calculateVelocity().y) else pull.back()
    }
}

/** How far down a sheet is pulled, in pixels, and where it goes once let go. */
@VisibleForTesting
internal class SheetPull(private val scope: CoroutineScope) {
    var down by mutableFloatStateOf(0f)
        private set

    /** How tall the sheet is, as far as it goes down. */
    private var tall = 0f

    fun tallAs(px: Float) {
        tall = px
    }

    private var settling: Job? = null

    /** Let go to go out: from there it is on its way out of sight, and stays out of sight, as what shows it drops it. */
    private var dismiss by mutableStateOf<(() -> Unit)?>(null)
    val goingOut get() = dismiss != null

    /** This touch moved the sheet: a fling is the sheet's to let go only then, not one of the content's while an earlier pull settles. */
    private var moved = false

    /** A finger is on the sheet, which only a finger pulls: a scroll that isn't one leaves it where it is. */
    private var touching = false

    /** The fingers of this touch that are on the sheet, rather than beside it: one held on it may be about to catch it. */
    private val onIt = mutableSetOf<PointerId>()

    fun fingerOn(finger: PointerId) {
        onIt += finger
    }

    /** Put away, and not yet dropped by what shows it. */
    private var away = false

    /** The last touch was taken back by Android, so what comes of its end is not a let go. */
    private var taken = false

    fun touchStarted() {
        // Hold the sheet under a finger that landed on it. Even between the down and
        // up of one tap the spring can move a button past the finger. A lift puts the sheet
        // away, a pull catches it, and a finger left resting on it lets it continue out.
        dismiss?.let { settle(0f, it, waitForTap = true) }
        onIt.clear()
        touching = true
        taken = false
        moved = false
    }

    fun touchEnded() {
        touching = false
    }

    /** Android took the touch back, as it does to hand it to a gesture: not let go, so the sheet goes back up. */
    fun touchTaken() {
        touching = false
        taken = true
        back()
    }

    /** Pulls it [px] further down, or back up, no higher than open, and returns how much of that it took. */
    fun by(px: Float): Float {
        settling?.cancel()
        dismiss = null
        val from = down
        down = (from + px).coerceIn(0f, maxOf(tall, from))
        moved = true
        return down - from
    }

    /** Back up to where it opened, if it's down. */
    fun back() {
        if (down <= 0f) return
        settling?.cancel()
        dismiss = null
        scope.launchKept({ settling = it }) { animate(down, 0f) { value, _ -> fall(value) } }
    }

    /** Where the animation is, no higher than open: a flick up, or a spring's overshoot, must not take the sheet above it. */
    private fun fall(to: Float) {
        down = to.coerceAtLeast(0f)
    }

    /**
     * Put away: [gone] is told, once, however many ways it's put away. What shows it drops it then, in a frame or two. One still
     * here after [KEPT_NANOS] was kept, or shown again at once, as a tap on what opens it can: it is a sheet to put away again,
     * and if it went out, it comes back up, rather than staying out of sight with nothing in sight to put it away.
     */
    fun putAway(gone: () -> Unit) {
        if (away) return
        away = true
        gone()
        scope.launch {
            waitForPress()
            away = false
            if (goingOut) back()
        }
    }

    private suspend fun waitForPress() {
        val from = withFrameNanos { it }
        var now = from
        while (now - from < KEPT_NANOS) now = withFrameNanos { it }
    }

    /**
     * A finger's press is done somewhere: a sheet still going out is put away now, before that press ends on what it's on.
     * A finger that caught the sheet stopped it going out before it was lifted, so that sheet stays; one only held on
     * it, not yet lifted, may be about to catch it.
     */
    fun pressDone(finger: PointerId, lifted: Boolean, gone: () -> Unit) {
        if (goingOut && (lifted || finger !in onIt)) putAway(gone)
    }

    /**
     * Let go at [velocity], down positive: past [far], or flicked down faster than [flick], it goes down and out of sight,
     * then is [putAway], as soon as it is there; else back up. Once out it stays out of sight, as what shows it drops it.
     */
    fun letGo(velocity: Float, far: Float, flick: Float, gone: () -> Unit) {
        val out = velocity >= flick || (velocity > -flick && down >= far)
        settle(velocity, if (out) gone else null, waitForTap = false)
    }

    private fun settle(velocity: Float, gone: (() -> Unit)?, waitForTap: Boolean) {
        settling?.cancel()
        dismiss = gone
        scope.launchKept({ settling = it }) {
            if (waitForTap) waitForPress()
            var arrived = false
            // Put away as soon as it's drawn out of sight, as its offset is rounded to a pixel, not once its spring has settled
            // there, which it only nears. It stays there: what shows it drops it.
            fun arrive() {
                if (gone != null && !arrived && down.roundToInt() >= tall) {
                    arrived = true
                    putAway(gone)
                }
            }
            val follow = { value: Float, _: Float ->
                fall(value)
                arrive()
            }
            animate(down, if (gone != null) tall else 0f, velocity, block = follow)
            // The sheet may be taller by the time it's down there, as a long answer arriving makes it: on to its height now.
            while (gone != null && !arrived) animate(down, tall, block = follow)
        }
    }

    /**
     * Down past the top of what's in the sheet, the sheet is pulled, and back up, it's let back before that scrolls again.
     * Only a finger's scroll does either, and one with a finger on the sheet: a scroll that's no finger's, like a screen
     * reader's, or a fling that goes on after the finger left, leaves the sheet where it is, even as it settles.
     */
    fun pastTop(letGo: (Float) -> Unit) = object : NestedScrollConnection {
        /** A scroll is the sheet's to take only when a finger makes it, with a finger on the sheet. */
        private fun isFingers(source: NestedScrollSource) = source == NestedScrollSource.UserInput && touching

        override fun onPreScroll(available: Offset, source: NestedScrollSource) =
            if (available.y < 0f && down > 0f && isFingers(source)) Offset(0f, by(available.y)) else Offset.Zero

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
            if (available.y > 0f && isFingers(source)) Offset(0f, by(available.y)) else Offset.Zero

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (down <= 0f || !moved) return Velocity.Zero
            if (!taken) letGo(available.y)
            return available
        }
    }
}

/** How long a sheet put away waits for what shows it to drop it before it's taken as kept: some frames, at any frame rate. */
private const val KEPT_NANOS = 150_000_000L

/** How far Material's sheet is dragged down before it goes once let go, and how fast a flick that puts it away is. */
private val SHEET_FAR = 56.dp
private val SHEET_FLICK = 125.dp

/**
 * A tap beside what's over the screen puts it away; the remote has Back for that, so it takes no focus. With a
 * [closeLabel], TalkBack reads it and can click it to put the thing away: semantics only, so it is still no stop for the remote.
 */
@Composable
private fun Scrim(onDismiss: () -> Unit, closeLabel: String?, taps: Boolean, fade: () -> Float) {
    Spacer(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = fade() }
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
            .then(if (taps) Modifier.pointerInput(onDismiss) { detectTapGestures { onDismiss() } } else Modifier)
            .then(if (closeLabel == null) Modifier else Modifier.semantics { contentDescription = closeLabel; traversalIndex = 1f; onClick { onDismiss(); true } })
    )
}

/**
 * A [DropdownMenu], or in a touch cover an inline sheet so a predictive Back gesture puts away only
 * the menu instead of hitting Android 16's popup Back crash over a service window. It only hands its
 * parts to [InlineSheet] or [DropdownMenu], so it has no scope of its own to restart.
 */
@Composable
@NonRestartableComposable
internal fun ScreenMenu(opener: RemoteTarget?, expanded: Boolean, onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val overlays = LocalOverlays.current
    if (overlays != null && LocalSheetsDrag.current) {
        if (expanded) {
            InOverlay(overlays, opener) {
                InlineSheet(onDismissRequest, overlays, drags = true) {
                    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp), content = content)
                }
            }
        }
    } else {
        DropdownMenu(expanded = expanded, onDismissRequest = onDismissRequest, content = content)
    }
}

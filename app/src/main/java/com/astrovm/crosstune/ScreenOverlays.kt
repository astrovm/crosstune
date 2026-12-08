package com.astrovm.crosstune

import androidx.compose.ui.node.LayoutAwareModifierNode
import kotlinx.coroutines.launch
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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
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

/*
 * A dialog or a sheet is a window of its own, which Crosstune can only open from an activity. The
 * cover over another app, on a TV or over a phone's app that only plays in front, is a window of a
 * service's, with none: there, and on a TV anywhere, they're drawn inside the screen instead, over
 * what's under them, where the remote can reach them, and where Back puts them away.
 */

/** What's drawn over the screen, the last on top; null where dialogs and sheets are windows. */
private val LocalOverlays = staticCompositionLocalOf<Overlays?> { null }

/**
 * What's drawn over a screen, the last on top. As the last is put away, [putAway] is told whether it had
 * an opener of its own to give the remote back to, and says whether it gave the remote somewhere itself.
 */
internal class Overlays(private val putAway: (own: Boolean) -> Boolean) {
    val screen = FocusRequester()
    val shown = mutableStateListOf<Overlay>()

    /** Whether a dialog or sheet is shown now, rather than as of the last recomposition. */
    val any get() = shown.isNotEmpty()

    /** [overlay] put away: the remote goes back to its opener, unless the last one, with none of its own, was given somewhere. */
    fun gone(overlay: Overlay) {
        val own = overlay.opener !== screen
        if (shown.isEmpty() && putAway(own)) return
        overlay.opener.requestFocus()
    }
}

/** Room for dialogs and sheets over a screen, kept where [putAway] can say where the remote goes as the last goes. */
@Composable
internal fun rememberOverlays(putAway: (own: Boolean) -> Boolean) = remember { Overlays(putAway) }

/** One dialog or sheet shown, and what to give the remote back to when it's put away. */
internal class Overlay(val content: State<@Composable () -> Unit>, val opener: FocusRequester) {
    val focus = FocusRequester()
}

/** Whether this is drawn in an activity's window, over which a dialog or sheet can open a window of its own. */
@Composable
internal fun inAnActivity(): Boolean = LocalContext.current is Activity

/** Draws [content], the screen, with room over it in [overlays] for [ScreenAlert]s and [ScreenSheet]s, where [inside]. */
@Composable
internal fun WithOverlays(inside: Boolean, overlays: Overlays, content: @Composable () -> Unit) {
    if (!inside) return content()
    CompositionLocalProvider(LocalOverlays provides overlays) {
        Box {
            Box(Modifier.focusRequester(overlays.screen).focusGroup()) { content() }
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
            .focusRequester(overlay.focus)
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
private fun InOverlay(overlays: Overlays, opener: FocusRequester?, content: @Composable () -> Unit) {
    val latest = rememberUpdatedState(content)
    DisposableEffect(overlays) {
        val overlay = Overlay(latest, opener ?: overlays.shown.lastOrNull()?.focus ?: overlays.screen)
        overlays.shown.add(overlay)
        // Once it's gone, the remote goes back to what opened it, before what gives it somewhere else once it's gone,
        // like the song picker, which so has the last word. Gone with the screen it was over, when it's that that put it away.
        onDispose {
            overlays.shown.remove(overlay)
            overlays.gone(overlay)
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
    opener: FocusRequester? = null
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
internal fun ScreenSheet(onDismiss: () -> Unit, opener: FocusRequester? = null, content: @Composable ColumnScope.() -> Unit) {
    val overlays = LocalOverlays.current
    if (overlays == null) {
        // Open all the way, so one back closes it rather than lowering it halfway first. Kept clear of the
        // status bar by hand: Material's own pads its top by however much of it the sheet is under, so one
        // about as tall as the screen grew as it was dragged up, which moved it again, and it shook.
        ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberBottomSheetState(SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)), modifier = Modifier.statusBarsPadding(), content = content)
    } else {
        InOverlay(overlays, opener) { InlineSheet(onDismiss, content = content) }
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
        Scrim(onDismiss, closeLabel = null)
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
 * A sheet rising from the bottom over what's under it, which a tap beside it, or Back, puts away. The
 * player's up next is one too, as it's over the player rather than in a window of its own.
 */
@Composable
internal fun InlineSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onDismiss)
    // A group read in the order of its parts' indexes, so the scrim, which fills the screen from the top, is read after the sheet.
    Box(contentAlignment = Alignment.BottomCenter, modifier = Modifier.fillMaxSize().semantics { isTraversalGroup = true }) {
        // The label Material's own sheet gives its scrim, which says what Compose UI's does in a language of its own.
        Scrim(onDismiss, stringResource(R.string.close_sheet))
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .statusBarsPadding()
                .padding(top = 48.dp)
                .widthIn(max = ContentMaxWidth)
                .fillMaxWidth()
                .keepsTheRemote()
        ) {
            Column(modifier = Modifier.navigationBarsPadding().padding(top = 24.dp), content = content)
        }
    }
}

/**
 * A tap beside what's over the screen puts it away; the remote has Back for that, so it takes no focus. With a
 * [closeLabel], TalkBack reads it and can click it to put the thing away: semantics only, so it is still no stop for the remote.
 */
@Composable
private fun Scrim(onDismiss: () -> Unit, closeLabel: String?) {
    Spacer(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
            .pointerInput(onDismiss) { detectTapGestures { onDismiss() } }
            .then(if (closeLabel == null) Modifier else Modifier.semantics { contentDescription = closeLabel; traversalIndex = 1f; onClick { onDismiss(); true } })
    )
}

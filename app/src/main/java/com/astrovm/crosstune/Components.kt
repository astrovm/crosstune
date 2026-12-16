package com.astrovm.crosstune

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.material3.ripple
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Shape
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onSubscription
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Density
import kotlin.math.ceil
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.border
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.dp

internal const val ARTWORK_TAG = "artwork"
internal const val LOGO_TAG = "logo"

/** Widest the content gets on tablets and in landscape, so lines stay easy to read. */
internal val ContentMaxWidth = 600.dp

@Composable
internal fun AppIcon(@DrawableRes id: Int, contentDescription: String?, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Icon(painterResource(id), contentDescription = contentDescription, modifier = modifier, tint = tint)
}

/**
 * Casting the song to a TV: plain while it can be, lit with the TV's name for a description while it is. Either way a tap
 * is the same one, as there is one TV to choose or one to look after.
 */
@Composable
internal fun CastButton(state: UiState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val to = state.castingTo
    IconButton(onClick = onClick, modifier = modifier) {
        AppIcon(
            if (to != null) R.drawable.ic_cast_connected else R.drawable.ic_cast,
            contentDescription = castDescription(to),
            tint = if (to != null) MaterialTheme.colorScheme.primary else LocalContentColor.current
        )
    }
}

@Composable
internal fun castDescription(to: String?) = if (to != null) stringResource(R.string.casting_to_tv, to) else stringResource(R.string.cast_to_tv)

@Composable
internal fun BackButton(onBack: () -> Unit) = IconButton(onClick = onBack) {
    AppIcon(R.drawable.ic_arrow_back, contentDescription = stringResource(R.string.back_button))
}

internal fun TextStyle.scaled(scale: Float): TextStyle = copy(fontSize = fontSize * scale, lineHeight = lineHeight * scale)

/** Row swiped away to remove, revealing its red background only once dragged. */
@Composable
internal fun SwipeToRemoveRow(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    val swipe = rememberSwipeToDismissBoxState()
    SwipeToDismissBox(
        state = swipe,
        onDismiss = { onDismiss() },
        // Only while it's swiped, so its color never shows at a resting row's rounded edge.
        backgroundContent = { if (swipe.dismissDirection != SwipeToDismissBoxValue.Settled) RemoveBackground(swipe.dismissDirection) },
        modifier = modifier.clip(MaterialTheme.shapes.medium),
        content = content
    )
}

/** That the phone can't reach the internet, in the error color: a state, not a button. */
@Composable
internal fun Offline(modifier: Modifier = Modifier, iconSize: Dp = 24.dp) {
    Box(modifier, contentAlignment = Alignment.Center) {
        AppIcon(R.drawable.ic_cloud_off, contentDescription = stringResource(R.string.offline), modifier = Modifier.size(iconSize), tint = MaterialTheme.colorScheme.error)
    }
}

/**
 * The launcher icon's note and arrow without its badge, tinted from the theme so they read on both
 * light and dark backgrounds. (Compose can't paint the adaptive icon itself.)
 */
@Composable
internal fun AppLogo(modifier: Modifier = Modifier, size: Dp = 20.dp) {
    Box(modifier = modifier.testTag(LOGO_TAG).size(size)) {
        Image(
            painterResource(R.drawable.ic_logo_note),
            contentDescription = null,
            colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurface),
            modifier = Modifier.fillMaxSize()
        )
        Image(
            painterResource(R.drawable.ic_logo_arrow),
            contentDescription = null,
            colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.primary),
            modifier = Modifier.fillMaxSize()
        )
    }
}

/** Small heading above a group, optionally with an explanation and a trailing action. */
@Composable
internal fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    action: @Composable (() -> Unit)? = null
) {
    Column(modifier = modifier.padding(top = 28.dp, bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            action?.invoke()
        }
        if (description != null) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

/**
 * Rounded container that groups related rows, a hairline between each two of them, drawn by the
 * group itself so none is ever missing or left at its edge, however rows come and go. A row that
 * takes no room gets none. It grows and shrinks smoothly as rows come and go, so nothing jumps.
 */
@Composable
internal fun Group(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shape = MaterialTheme.shapes.large
    Surface(
        modifier = modifier.fillMaxWidth().animateContentSize(Motion.size),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        // Its rows' focus rings take its rounded shape, so the first and the last aren't cut off at its corners.
        CompositionLocalProvider(LocalIndication provides focusRing(shape)) {
            val color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
            // Where each hairline goes, from the last time the rows were placed, for drawing them there.
            val between = remember { mutableListOf<Int>() }
            Layout(
                content = content,
                modifier = Modifier.drawWithContent {
                    drawContent()
                    val inset = GROUP_INSET.toPx()
                    val thickness = DividerDefaults.Thickness.toPx()
                    between.forEach { top ->
                        val y = top + thickness / 2
                        drawLine(color, Offset(inset, y), Offset(size.width - inset, y), thickness)
                    }
                }
            ) { measurables, constraints ->
                val thickness = DividerDefaults.Thickness.roundToPx()
                val rows = measurables.map { it.measure(constraints.copy(minHeight = 0)) }.filter { it.height > 0 }
                val height = rows.sumOf { it.height } + thickness * (rows.size - 1).coerceAtLeast(0)
                // As wide as the group, which fills its width.
                layout(constraints.maxWidth, height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
                    between.clear()
                    var y = 0
                    rows.forEachIndexed { index, row ->
                        if (index > 0) {
                            between += y
                            y += thickness
                        }
                        row.placeRelative(0, y)
                        y += row.height
                    }
                }
            }
        }
    }
}

/** How far in from a group's sides its hairlines start and end. */
private val GROUP_INSET = 20.dp

/** Label with an optional supporting line and a switch; the whole row toggles. */
@Composable
internal fun SettingSwitch(
    label: String,
    description: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    // The switch beside its words, or under them where a word of theirs wouldn't fit beside it.
    LabelAndValue(
        label = {
            Column {
                LabelText(label, style = MaterialTheme.typography.bodyLarge)
                description?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .returnsFocus(label)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        gap = 16.dp
    ) {
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** Covers, and their colors, already worked out, so one shown again is there at once rather than fading in. */
internal interface Covers {
    fun cover(url: String): ImageBitmap?
    fun color(url: String): Color?
    fun keepColor(url: String, color: Color)

    /** The address of each cover whose picture changed on the server and was fetched again, as it happens. */
    val refreshed: SharedFlow<String>
}

internal val LocalCovers = staticCompositionLocalOf<Covers?> { null }

/**
 * Square cover that fades in once loaded, or is there at once when it was. Until then, or when
 * there's none, a tile with a music note keeps the layout steady.
 */
@Composable
internal fun CoverArt(url: String?, load: suspend (String) -> ImageBitmap?, size: Dp, modifier: Modifier = Modifier) {
    val covers = LocalCovers.current
    val image by produceState(initialValue = url?.let { covers?.cover(it) }, url) {
        covers.showAndAgain(url) { value = url?.let { load(it) } }
    }
    val alpha by animateFloatAsState(targetValue = if (image != null) 1f else 0f, label = "cover")
    Surface(
        modifier = modifier.size(size),
        shape = if (size >= 72.dp) MaterialTheme.shapes.medium else MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painterResource(R.drawable.ic_music_note),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(size * 0.4f)
                    .alpha(1f - alpha)
            )
            image?.let {
                // Decorative: the title and artist sit right beside it.
                Image(
                    bitmap = it,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(alpha)
                        .testTag(ARTWORK_TAG)
                )
            }
        }
    }
}

/**
 * Shows [url]'s cover now, and again each time the loader fetches it again because it changed. It listens
 * before it shows, so a picture that comes meanwhile is not missed.
 */
private suspend fun Covers?.showAndAgain(url: String?, show: suspend () -> Unit) {
    if (this == null) return show()
    refreshed.onSubscription { show() }.filter { it == url }.collect { show() }
}

/**
 * The color a cover leans to, for the glow behind it and the lyrics' backdrop: its average,
 * brightened so a dark cover still tints, or null until it's loaded or when there's none.
 */
@Composable
internal fun coverColor(url: String?, load: suspend (String) -> ImageBitmap?): Color? {
    val covers = LocalCovers.current
    val color by produceState(initialValue = url?.let { covers?.color(it) }, url) {
        // Again when the picture's fetched again, for the color it leans to now.
        covers.showAndAgain(url) {
            value = url?.let { cover ->
                load(cover)?.let { image ->
                    // Off the main thread: scaling a whole cover down takes a frame or two.
                    val pixel = withContext(Dispatchers.Default) { Bitmap.createScaledBitmap(image.asAndroidBitmap(), 1, 1, true).getPixel(0, 0) }
                    val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(pixel, it) }
                    Color.hsv(hsv[0], hsv[1].coerceIn(0.35f, 0.9f), hsv[2].coerceIn(0.55f, 0.95f))
                }?.also { covers?.keepColor(cover, it) }
            }
        }
    }
    return color
}

/** Opens a web page in the browser; with none to open it, says so rather than crashing. */
@Composable
internal fun rememberWebOpener(): (String) -> Unit {
    val handler = LocalUriHandler.current
    val context = LocalContext.current
    val noApp = stringResource(R.string.error_no_app_to_open)
    return remember(handler, context, noApp) {
        { url ->
            try {
                handler.openUri(url)
            } catch (_: IllegalArgumentException) {
                // What Compose throws when no app can open it, in place of ActivityNotFoundException.
                Toast.makeText(context, noApp, Toast.LENGTH_SHORT).show()
            }
        }
    }
}

/** A button for something Shizuku may fix in one tap, with a spinner beside its [label] while it's [fixing]. */
@Composable
internal fun OneTapButton(label: String, onClick: () -> Unit, fixing: Boolean) {
    TextButton(onClick = onClick, enabled = !fixing) {
        if (fixing) {
            CircularProgressIndicator(
                strokeWidth = 2.dp,
                modifier = Modifier.padding(end = ButtonDefaults.IconSpacing).size(ButtonDefaults.IconSize)
            )
        }
        Text(label)
    }
}

/**
 * The app's slider: a thin track with a round knob, which grows while it's held, as music apps have
 * it; without the dot Material marks the track's end with, or one for each step.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null
) {
    val held = remember { MutableInteractionSource() }
    val pressed by held.collectIsPressedAsState()
    val dragged by held.collectIsDraggedAsState()
    val knob by animateDpAsState(if (pressed || dragged) 20.dp else 14.dp, label = "knob")
    val colors = SliderDefaults.colors(inactiveTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f))
    val state = remember(steps, valueRange) { SliderState(value, steps, valueRange) }
    state.value = value
    Slider(
        state = state,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        onValueChangeFinished = onValueChangeFinished,
        colors = colors,
        interactionSource = held,
        thumb = { Box(Modifier.size(knob).background(if (enabled) colors.thumbColor else colors.disabledThumbColor, CircleShape)) },
        track = { slider ->
            SliderDefaults.Track(
                sliderState = slider,
                modifier = Modifier.height(4.dp),
                enabled = enabled,
                colors = colors,
                drawStopIndicator = null,
                drawTick = { _, _ -> },
                thumbTrackGapSize = 0.dp,
                trackInsideCornerSize = 2.dp
            )
        }
    )
}

/**
 * A slider a TV remote passes through: left and right slide it, up and down move on as from
 * anything else, where the slider would take them too, and a ring says the remote is on it.
 */
@Composable
internal fun Modifier.slidesSideways(): Modifier {
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    return this
        .onFocusChanged { focused = it.hasFocus }
        .then(if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.small) else Modifier)
        .upAndDownLeave(focus)
}

/** A tick by the choice picked in a menu, so it's clear which it is without its color; nothing by the others. */
@Composable
internal fun PickedMark(picked: Boolean) {
    if (picked) AppIcon(R.drawable.ic_check, contentDescription = null, modifier = Modifier.size(20.dp).testTag(PICKED_TAG))
}

/** The tick by a menu's picked choice, which says nothing of its own: the choice is heard as selected. */
internal const val PICKED_TAG = "picked"

/** One choice in a menu, with [icon] before it and a tick by the one [picked], which TalkBack hears as selected too. */
@Composable
internal fun PickedChoice(text: String, picked: Boolean, onClick: () -> Unit, icon: (@Composable () -> Unit)? = null) {
    DropdownMenuItem(
        // Room above and below, so two choices that each wrap at a large font don't run into one block of text.
        text = { Text(text, modifier = Modifier.padding(vertical = 8.dp)) },
        leadingIcon = icon,
        trailingIcon = { PickedMark(picked) },
        modifier = Modifier.semantics { selected = picked },
        onClick = onClick
    )
}

/**
 * A row with a button inside it, as Recent's ▶ or Practice's pencil. Looking right of the row never finds the
 * button, nor looking left of the button the row, so a remote or keyboard is sent between them here.
 */
internal class RowButtonFocus {
    private val row = FocusRequester()
    /** The button's, to give the remote back to it once what it opened is put away. */
    val button = FocusRequester()
    private var onButton = false

    /** On the row, before what makes it clickable. */
    val rowModifier: Modifier = Modifier
        .onKeyEvent { event ->
            val to = when {
                event.type != KeyEventType.KeyDown -> null
                event.key == Key.DirectionRight && !onButton -> button
                event.key == Key.DirectionLeft && onButton -> row
                else -> null
            }
            // Only a move made is the key's: a row with no button, as All songs, lets it go on.
            to?.requestFocus() == true
        }
        .focusRequester(row)

    /** On the button inside it. */
    val buttonModifier: Modifier = Modifier.focusRequester(button).onFocusChanged { onButton = it.isFocused }

    /** Gives the remote to the row, as when the song it opened is put away; false while the row isn't placed yet. */
    private fun focusRow(): Boolean = row.requestFocus()

    /** Recent can come back a few frames before its row is ready to take the remote. */
    suspend fun focusOncePlaced() {
        var frames = 0
        while (!focusRow() && frames++ < FOCUS_FRAMES) withFrameNanos {}
    }
}

private const val FOCUS_FRAMES = 5

@Composable
internal fun rememberRowButtonFocus(): RowButtonFocus = remember { RowButtonFocus() }

/**
 * Press and focus for a control clipped to [shape], so a remote's focus ring follows that shape. With the default
 * ripple the ring is square, and the clip cuts its corners off.
 */
internal fun focusRing(shape: Shape): IndicationNodeFactory = ripple(focusRingShape = shape)

/**
 * How far in from a clickable's edge its focus ring reaches: Material's `RippleDefaults.InsetFocusRingThemeConfiguration`,
 * the one the theme sets, draws an outer stroke 2 dp wide at the edge and an inner one 3 dp wide, 1 dp in. It draws inside the clickable, over what's there.
 */
internal val FOCUS_RING_ROOM = 4.dp

/**
 * The pixels a focus ring takes of [by]: Material draws it with float pixels, 4 dp of them at a density of 1.33 being 5.33, so
 * the room for it is rounded up, not to the nearest, or the ring's last pixel would lie on what's in the row.
 */
internal fun Density.ringRoomPx(by: Dp = FOCUS_RING_ROOM): Int = ceil(by.toPx()).toInt().coerceAtLeast(0)

/**
 * A row's way to leave its focus ring room without moving its content: [row], the row's own touch area and look, reaches [by] beyond
 * the room it's given at both sides, into the padding of the card around it, so the clickable in it is that much wider, and the row
 * then pads its content back in by the same. The ring lies in that padding then, and what's in the row stays where it was. Both are the
 * same pixels, [ringRoomPx], which is what keeps them together. A reach of nothing, or less, leaves the row as it is.
 */
internal fun Modifier.ringRoom(by: Dp = FOCUS_RING_ROOM, row: Modifier.() -> Modifier): Modifier = reachingBy(by).row().paddedBy(by)

private fun Modifier.reachingBy(by: Dp): Modifier = layout { measurable, constraints ->
    val room = ringRoomPx(by)
    val placeable = measurable.measure(constraints.offset(horizontal = room * 2))
    layout((placeable.width - room * 2).coerceAtLeast(0), placeable.height) { placeable.place(-room, 0) }
}

private fun Modifier.paddedBy(by: Dp): Modifier = layout { measurable, constraints ->
    val room = ringRoomPx(by)
    val placeable = measurable.measure(constraints.offset(horizontal = -room * 2))
    layout(placeable.width + room * 2, placeable.height) { placeable.place(room, 0) }
}

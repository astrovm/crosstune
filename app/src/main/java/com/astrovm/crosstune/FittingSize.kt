package com.astrovm.crosstune

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/** How wide a text is drawn in a style, in pixels, at the font in use: to see whether it fits before it is laid out. */
@Composable
internal fun rememberTextWidth(): (String, TextStyle) -> Int {
    val measurer = rememberTextMeasurer()
    return remember(measurer) { { text, style -> measurer.measure(text, style).size.width } }
}

/**
 * The largest size, from [style]'s own down to the size it has at the usual font, at which [fits] holds for it: the first of its
 * sizes, a step smaller each, that does; the smallest where none does. [key] is what [fits] depends on besides the style.
 */
@Composable
internal fun rememberLargestSize(style: TextStyle, key: Any?, fits: (TextStyle) -> Boolean): TextUnit {
    val density = LocalDensity.current
    return remember(style, density, key) { largestSize(style, density.fontScale, fits) }
}

/** [rememberLargestSize] for a font that is [fontScale] times the usual. */
internal fun largestSize(style: TextStyle, fontScale: Float, fits: (TextStyle) -> Boolean): TextUnit {
    val largest = style.fontSize.value
    val smallest = minOf(largest / fontScale, largest)
    val sizes = (0..((largest - smallest) / SIZE_STEP).toInt()).map { largest - it * SIZE_STEP }
    return (sizes.firstOrNull { size -> fits(style.copy(fontSize = size.sp)) } ?: smallest).sp
}

/** How much smaller each try at a size is, in sp. */
private const val SIZE_STEP = 0.25f

/**
 * The size a [value] is drawn in, so none of its words has to be broken to fit its [room] in pixels, as [widthOf] measures them: the size of [style], or
 * smaller, down to its size at the usual font. A word ends at a space, or after a hyphen, which it keeps; a text with neither, as Japanese, is one word.
 */
internal fun valueSize(value: String, style: TextStyle, room: Int, fontScale: Float, widthOf: (String, TextStyle) -> Int): TextUnit =
    largestSize(style, fontScale) { sized -> value.replace("-", "- ").split(' ').all { widthOf(it, sized) <= room } }

/** [valueSize] for the font in use, worked out again only when the value, its room or the style changes. */
@Composable
internal fun rememberValueSize(value: String, style: TextStyle, room: Int): TextUnit {
    val widthOf = rememberTextWidth()
    val fontScale = LocalDensity.current.fontScale
    return remember(widthOf, value, style, room, fontScale) { valueSize(value, style, room, fontScale, widthOf) }
}

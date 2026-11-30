package com.astrovm.crosstune

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.Hyphens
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
 * sizes, a step smaller each, that does; the smallest where none does. [key] is what [fits] depends on besides the style and the density, as the text measurer it asks.
 */
@Composable
internal fun rememberLargestSize(style: TextStyle, key: Any?, fits: (TextStyle) -> Boolean): TextUnit {
    val density = LocalDensity.current
    return remember(style, density, key) { largestSize(style, density.fontScale, fits) }
}

/** [rememberLargestSize] for a font that is [fontScale] times the usual. */
internal fun largestSize(style: TextStyle, fontScale: Float, fits: (TextStyle) -> Boolean): TextUnit {
    val largest = style.fontSize.value
    val smallest = smallestSize(style, fontScale).value
    val sizes = (0..((largest - smallest) / SIZE_STEP).toInt()).map { largest - it * SIZE_STEP }
    return (sizes.firstOrNull { size -> fits(style.copy(fontSize = size.sp)) } ?: smallest).sp
}

/** The smallest size [largestSize] gives [style]: the one it has at the usual font, which is its own where the font is the usual or smaller. */
internal fun smallestSize(style: TextStyle, fontScale: Float): TextUnit = minOf(style.fontSize.value / fontScale, style.fontSize.value).sp

/** How much smaller each try at a size is, in sp. */
private const val SIZE_STEP = 0.25f

/**
 * The size a [value] is drawn in, so none of its words has to be broken to fit its [room] in pixels, as [widthOf] measures them: the size of [style], or
 * smaller, down to its size at the usual font. A word ends at a space, or after a hyphen, which it keeps; a text with neither, as Japanese, is one word.
 */
internal fun valueSize(value: String, style: TextStyle, room: Int, fontScale: Float, widthOf: (String, TextStyle) -> Int): TextUnit =
    largestSize(style, fontScale) { sized -> value.replace("-", "- ").split(' ').all { widthOf(it, sized) <= room } }

/**
 * Whether a [value] drawn in [size] may be hyphenated by Android. Its own hyphen is a place to break only where hyphenation is on, as Android
 * keeps "App-Sprache" on one line otherwise, so a value with one has it on. Any other has it on only at the [smallest] size, where a word that
 * does not fit would be cut off: above that, its words fit whole, and no letter of one is to be left at a line's end.
 */
internal fun valueHyphens(value: String, size: TextUnit, smallest: TextUnit): Hyphens = if (size == smallest || '-' in value) Hyphens.Auto else Hyphens.None

/** [valueSize] for the font in use, worked out again only when the value, its room or the style changes. */
@Composable
internal fun rememberValueSize(value: String, style: TextStyle, room: Int): TextUnit {
    val widthOf = rememberTextWidth()
    val fontScale = LocalDensity.current.fontScale
    return remember(widthOf, value, style, room, fontScale) { valueSize(value, style, room, fontScale, widthOf) }
}

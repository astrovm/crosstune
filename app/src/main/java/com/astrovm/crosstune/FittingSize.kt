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
 * sizes, a step smaller each, that does; the smallest where none does. [keys] are what [fits] depends on.
 */
@Composable
internal fun rememberLargestSize(style: TextStyle, vararg keys: Any?, fits: (TextStyle) -> Boolean): TextUnit {
    val widthOf = rememberTextWidth()
    val density = LocalDensity.current
    return remember(widthOf, style, density, *keys) {
        val largest = style.fontSize.value
        val smallest = minOf(largest / density.fontScale, largest)
        val sizes = (0..((largest - smallest) / SIZE_STEP).toInt()).map { largest - it * SIZE_STEP }
        sizes.firstOrNull { size -> fits(style.copy(fontSize = size.sp)) }.let { (it ?: smallest).sp }
    }
}

/** How much smaller each try at a size is, in sp. */
private const val SIZE_STEP = 0.25f

/**
 * The size a [value] is drawn in, so none of its words has to be broken to fit its [room] in pixels: the size of [style], or
 * smaller, down to its size at the usual font. A word ends at a space or a hyphen; a text with neither, as Japanese, is one word.
 */
@Composable
internal fun rememberValueSize(value: String, style: TextStyle, room: Int): TextUnit {
    val widthOf = rememberTextWidth()
    return rememberLargestSize(style, value, room) { sized -> value.split(WORD_END).all { widthOf(it, sized) <= room } }
}

/** Where a word ends: after a hyphen, or at a space. */
private val WORD_END = Regex("(?<=-)|\\s+")

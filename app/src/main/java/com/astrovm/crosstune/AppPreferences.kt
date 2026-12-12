package com.astrovm.crosstune

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/** The activity, playback services and widgets share the same private settings. */
internal fun Context.appPreferences(): SharedPreferences =
    getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)

internal fun <E : Enum<E>> SharedPreferences.choice(key: String, entries: List<E>, default: E): E {
    val saved = getString(key, null)
    return entries.firstOrNull { it.name == saved } ?: default
}

private const val KEY_FLOATING_BACKGROUND = "floating_background"
private const val KEY_FLOATING_SCALE = "floating_scale"
private const val KEY_FLOATING_PREVIOUS_LINE = "floating_previous_line"
private const val KEY_FLOATING_LEFT = "floating_left"
private const val KEY_FLOATING_VISUALS = "floating_visuals"
private const val KEY_FLOATING_NEXT_LINE = "floating_next_line"
private const val KEY_FLOATING_LOCKED = "floating_locked"
private const val KEY_FLOATING_TOP = "floating_top"

internal fun SharedPreferences.floatingOptions(): FloatingOptions {
    val defaults = FloatingOptions()
    return FloatingOptions(
        background = getFloat(KEY_FLOATING_BACKGROUND, defaults.background),
        scale = getFloat(KEY_FLOATING_SCALE, defaults.scale),
        previousLine = getBoolean(KEY_FLOATING_PREVIOUS_LINE, defaults.previousLine),
        nextLine = getBoolean(KEY_FLOATING_NEXT_LINE, defaults.nextLine),
        locked = getBoolean(KEY_FLOATING_LOCKED, defaults.locked),
        left = getInt(KEY_FLOATING_LEFT, defaults.left),
        top = getInt(KEY_FLOATING_TOP, defaults.top),
        visuals = getBoolean(KEY_FLOATING_VISUALS, defaults.visuals)
    )
}

internal fun SharedPreferences.saveFloatingOptions(options: FloatingOptions) = edit {
    putFloat(KEY_FLOATING_BACKGROUND, options.background)
    putFloat(KEY_FLOATING_SCALE, options.scale)
    putBoolean(KEY_FLOATING_PREVIOUS_LINE, options.previousLine)
    putBoolean(KEY_FLOATING_NEXT_LINE, options.nextLine)
    putBoolean(KEY_FLOATING_LOCKED, options.locked)
    putInt(KEY_FLOATING_LEFT, options.left)
    putInt(KEY_FLOATING_TOP, options.top)
    putBoolean(KEY_FLOATING_VISUALS, options.visuals)
}

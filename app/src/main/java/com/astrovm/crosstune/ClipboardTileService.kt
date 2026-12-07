package com.astrovm.crosstune

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService
import androidx.annotation.StringRes

/** Quick Settings tile that opens whatever music link is on the clipboard. */
class ClipboardTileService : TileService() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    // Android's own does nothing, and doesn't ask to be called.
    override fun onStartListening() {
        labelInPickedLanguage(R.string.tile_label)
    }

    override fun onClick() {
        super.onClick()
        openAndCollapse(Intent().setClassName(this, MainActivity.PASTE_ALIAS).setAction(MainActivity.ACTION_PASTE_FROM_CLIPBOARD))
    }
}

/**
 * Names the tile in Crosstune's language. Android draws it with the label in the manifest, in the
 * phone's language, which below Android 13 isn't the one picked in Crosstune.
 */
internal fun TileService.labelInPickedLanguage(@StringRes label: Int) {
    val tile = qsTile ?: return
    tile.label = getString(label)
    tile.updateTile()
}

/** Opens [intent] from a tile, closing Quick Settings, as each Android version lets it. */
@SuppressLint("StartActivityAndCollapseDeprecated")
internal fun TileService.openAndCollapse(intent: Intent) {
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
    } else {
        @Suppress("DEPRECATION")
        startActivityAndCollapse(intent)
    }
}

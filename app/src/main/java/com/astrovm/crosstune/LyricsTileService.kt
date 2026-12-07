package com.astrovm.crosstune

import android.content.Context
import android.service.quicksettings.TileService

/**
 * Quick Settings tile that names the song playing nearby and shows its words, in time with it, from
 * wherever the phone is; leaving Crosstune then floats them over the other app.
 */
class LyricsTileService : TileService() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    // Android's own does nothing, and doesn't ask to be called.
    override fun onStartListening() {
        labelInPickedLanguage(R.string.tile_lyrics_label)
    }

    override fun onClick() {
        super.onClick()
        openAndCollapse(MainActivity.lyricsIntent(this))
    }
}

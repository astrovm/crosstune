package com.astrovm.crosstune

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicLong

/** An unlock can hide a lock that happened while an app waited to play or come back. */
internal fun PlaybackSource.unlockGuard(): () -> Boolean {
    val atStart = lockCount()
    val startedUnlocked = unlocked()
    return { startedUnlocked && unlocked() && lockCount() == atStart }
}

/** One counter for the app, even if the player and list have separate playback sources. */
internal class PhoneLocks private constructor(context: Context) {
    private val versions = AtomicLong()

    init {
        // A TV has no lock screen. Keep its existing check for whether it is in use.
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) {
            val events = IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                // Dismissing the lock screen can be the only sign of a lock while the screen stayed on.
                addAction(Intent.ACTION_USER_PRESENT)
            }
            // Both actions can only come from Android, so no receiver permission is needed.
            context.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    versions.incrementAndGet()
                }
            }, events)
        }
    }

    fun count(): Long = versions.get()

    companion object {
        private val byApp = WeakHashMap<Context, PhoneLocks>()

        fun shared(context: Context): PhoneLocks = synchronized(byApp) {
            val app = context.applicationContext
            byApp.getOrPut(app) { PhoneLocks(app) }
        }
    }
}

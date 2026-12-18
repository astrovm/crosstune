package com.astrovm.crosstune

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicLong

/** A lock followed by an unlock, Home or Recent apps cancels a return already in progress. */
internal fun PlaybackSource.unlockGuard(): () -> Boolean {
    val atStart = lockCount()
    val startedUnlocked = unlocked()
    return { startedUnlocked && unlocked() && lockCount() == atStart }
}

/** The player and the list must both notice when someone leaves during a wait. */
internal class PhoneLocks private constructor(context: Context) {
    private val versions = AtomicLong()
    private val phone = !context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

    init {
        // A TV has no lock screen. Keep its existing check for whether it is in use.
        if (phone) {
            val lockEvents = IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                // Dismissing the lock screen can be the only sign of a lock while the screen stayed on.
                addAction(Intent.ACTION_USER_PRESENT)
            }
            // Only Android can send these. System UI need not have Crosstune's private permission.
            context.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    versions.incrementAndGet()
                }
            }, lockEvents)
            // On older phones other apps can also ask to close system dialogs.
            val leftTheApp = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.getStringExtra(FloatingLyricsService.CLOSE_REASON) in FloatingLyricsService.LEFT_THE_APP) {
                        versions.incrementAndGet()
                    }
                }
            }
            val dialogs = IntentFilter(FloatingLyricsService.CLOSE_SYSTEM_DIALOGS)
            ContextCompat.registerReceiver(context, leftTheApp, dialogs, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
    }

    /** Opening another app from a notification cancels a return already in progress (Issue #1354). */
    fun leftApp() {
        if (phone) versions.incrementAndGet()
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

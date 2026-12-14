package com.astrovm.crosstune

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Puts a service in the foreground, as Android wants of one that goes on out of sight, behind a
 * quiet notification that says [title] and opens Crosstune.
 */
internal fun Service.startBehindNotice(channel: String, @StringRes channelName: Int, @StringRes title: Int, id: Int, type: Int) {
    val manager = getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(NotificationChannel(channel, getString(channelName), NotificationManager.IMPORTANCE_LOW))
    val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    val notification = NotificationCompat.Builder(this, channel)
        .setSmallIcon(R.drawable.ic_lyrics)
        .setContentTitle(getString(title))
        .setContentIntent(open)
        .setOngoing(true)
        .setSilent(true)
        .build()
    ServiceCompat.startForeground(this, id, notification, type)
}

package com.astrovm.crosstune

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat

/**
 * Keeps Crosstune running while the browser signs in with ChatGPT. Out of sight, Android may
 * freeze it, and then the browser, coming back to it, waits until Crosstune's opened again.
 */
class ChatGptSignInService : Service() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.words(newBase))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A short one: Android gives it three minutes, plenty for signing in.
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE else 0
        startBehindNotice(CHANNEL, R.string.chatgpt_channel, R.string.chatgpt_signing_in_notification, NOTIFICATION_ID, type)
        return START_NOT_STICKY
    }

    /** Out of time, it goes; signing in still finishes once Crosstune's opened again. */
    override fun onTimeout(startId: Int) = stopSelf()

    companion object {
        private const val CHANNEL = "chatgpt_sign_in"
        private const val NOTIFICATION_ID = 3

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, ChatGptSignInService::class.java))

        fun stop(context: Context) = context.stopService(Intent(context, ChatGptSignInService::class.java))
    }
}

package com.astrovm.crosstune

import android.content.Context
import android.content.pm.PackageManager

// Discovery and the TV receiver both need a registered app ID.
private const val PLACEHOLDER = "00000000"

internal fun platformCastSender(context: Context): CastSender = platformCastSender(context, BuildConfig.CAST_APP_ID)

internal fun platformCastReceiver(context: Context): CastReceiver = platformCastReceiver(context, BuildConfig.CAST_APP_ID)

internal fun platformCastSender(context: Context, appId: String): CastSender =
    if (appId == PLACEHOLDER || context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) NoCast
    else GoogleCastSender(context)

internal fun platformCastReceiver(context: Context, appId: String): CastReceiver =
    if (appId == PLACEHOLDER) NoCast else GoogleCastReceiver(context)

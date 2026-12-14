package com.pennywiseai.tracker.utils

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService

fun Context.canReadSms(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

/** Needed for live capture on its own: a revoke can drop it while READ_SMS stays. */
fun Context.canReceiveSms(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED

fun Context.isBackgroundRestricted(): Boolean? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        getSystemService<ActivityManager>()?.isBackgroundRestricted
    } else {
        null
    }

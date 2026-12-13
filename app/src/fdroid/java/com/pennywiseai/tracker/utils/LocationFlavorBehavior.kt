package com.pennywiseai.tracker.utils

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.core.content.ContextCompat
import com.pennywiseai.tracker.R

/**
 * F-Droid flavor location behavior:
 * - Requests ACCESS_BACKGROUND_LOCATION when enabling "Record Transaction Location"
 *   so incoming bank SMS transactions can optionally auto-capture location.
 */
object LocationFlavorBehavior {
    const val supportsBackgroundSmsLocation: Boolean = true
    const val allowOnlineGeocoder: Boolean = true

    fun settingsLocationPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
            // Android 10 supports requesting foreground + background ("Allow all the time") together.
            FOREGROUND_LOCATION_PERMISSIONS + Manifest.permission.ACCESS_BACKGROUND_LOCATION
        } else {
            // Android 11+ requires incremental request (foreground first, then background).
            FOREGROUND_LOCATION_PERMISSIONS
        }

    fun hasBackgroundLocationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return hasForegroundLocationPermission(context)
        }
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun requestBackgroundLocationIfNeeded(
        launcher: ActivityResultLauncher<String>,
        context: Context,
    ): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !hasBackgroundLocationPermission(context)) {
            launcher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            return true
        }
        return false
    }

    @StringRes
    fun recordLocationSubtitleRes(): Int = R.string.settings_record_location_subtitle_fdroid

    @StringRes
    fun locationRationaleDescRes(): Int = R.string.location_permission_rationale_desc_fdroid

    @StringRes
    fun faqLocationQuestionRes(): Int = R.string.faq_transaction_location_question_fdroid

    @StringRes
    fun faqLocationAnswerRes(): Int = R.string.faq_transaction_location_answer_fdroid

    @Composable
    @Suppress("UNUSED_PARAMETER")
    fun RecordLocationUnavailableDialog(onDismiss: () -> Unit) = Unit
}

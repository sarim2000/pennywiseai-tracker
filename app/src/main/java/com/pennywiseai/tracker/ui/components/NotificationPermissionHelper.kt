package com.pennywiseai.tracker.ui.components

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.pennywiseai.tracker.utils.findFragmentActivity

private const val PERMISSION_PREFS_NAME = "pennywise_permission_flags"
private const val KEY_ASKED_POST_NOTIFICATIONS = "asked_post_notifications"

/**
 * Returns a runner that ensures Android 13+ notification permission has been requested
 * (if not already granted or permanently denied) before executing [action].
 *
 * Never displays rationale dialogs or popups: if permanently denied or denied by the user,
 * silently skips asking / ignores denial and runs [action] immediately.
 */
@Composable
fun rememberNotificationPermissionThenRun(): (action: () -> Unit) -> Unit {
    val context = LocalContext.current
    val prefs = remember(context) {
        context.applicationContext.getSharedPreferences(PERMISSION_PREFS_NAME, Context.MODE_PRIVATE)
    }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        val next = pendingAction
        pendingAction = null
        next?.invoke()
    }

    return remember(context, prefs, launcher) {
        { action ->
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                action()
            } else {
                val activity = context.findFragmentActivity()
                val askedBefore = prefs.getBoolean(KEY_ASKED_POST_NOTIFICATIONS, false)
                val shouldShowRationale = activity != null &&
                    ActivityCompat.shouldShowRequestPermissionRationale(
                        activity,
                        Manifest.permission.POST_NOTIFICATIONS
                    )
                val canAskAgain = !askedBefore || shouldShowRationale
                if (!canAskAgain) {
                    action()
                } else {
                    prefs.edit().putBoolean(KEY_ASKED_POST_NOTIFICATIONS, true).apply()
                    pendingAction = action
                    launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
    }
}

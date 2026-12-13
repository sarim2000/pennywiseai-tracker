package com.pennywiseai.tracker.utils

import android.content.Context
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.Constants

/**
 * Standard (Google Play) flavor location behavior:
 * - Never declares or requests background location.
 * - Never auto-captures location when an SMS arrives.
 * - Never sends location coordinates outside the app (offline city matching only).
 */
object LocationFlavorBehavior {
    const val supportsBackgroundSmsLocation: Boolean = false
    const val allowOnlineGeocoder: Boolean = false

    fun settingsLocationPermissions(): Array<String> = FOREGROUND_LOCATION_PERMISSIONS

    @Suppress("UNUSED_PARAMETER")
    fun hasBackgroundLocationPermission(context: Context): Boolean = false

    @Suppress("UNUSED_PARAMETER")
    fun requestBackgroundLocationIfNeeded(
        launcher: ActivityResultLauncher<String>,
        context: Context,
    ): Boolean = false

    @StringRes
    fun recordLocationSubtitleRes(): Int = R.string.settings_record_location_subtitle

    @StringRes
    fun locationRationaleDescRes(): Int = R.string.location_permission_rationale_desc

    @StringRes
    fun faqLocationQuestionRes(): Int = R.string.faq_transaction_location_question

    @StringRes
    fun faqLocationAnswerRes(): Int = R.string.faq_transaction_location_answer

    @Composable
    fun RecordLocationUnavailableDialog(onDismiss: () -> Unit) {
        val linkText = stringResource(R.string.location_play_unavailable_link_text)
        val template = stringResource(R.string.location_play_unavailable_desc, "__FDROID__")
        val prefix = template.substringBefore("__FDROID__")
        val suffix = template.substringAfter("__FDROID__", "")

        val message = buildAnnotatedString {
            append(prefix)
            withLink(
                LinkAnnotation.Url(
                    url = Constants.Links.FDROID_URL,
                    styles = TextLinkStyles(
                        style = SpanStyle(
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium,
                            textDecoration = TextDecoration.Underline,
                        )
                    )
                )
            ) {
                append(linkText)
            }
            append(suffix)
        }

        AlertDialog(
            onDismissRequest = onDismiss,
            icon = {
                Icon(
                    imageVector = Icons.Default.Place,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = {
                Text(stringResource(R.string.location_play_unavailable_title))
            },
            text = {
                Text(text = message)
            },
            confirmButton = {
                TextButton(
                    onClick = onDismiss,
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(android.R.string.ok))
                }
            }
        )
    }
}

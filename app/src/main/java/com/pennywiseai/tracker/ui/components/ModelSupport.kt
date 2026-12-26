package com.pennywiseai.tracker.ui.components

import android.os.Process
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R

/**
 * The chat model's engine (LiteRT-LM) ships only 64-bit libraries, so in a
 * 32-bit process the model downloads but can never load (#1758). The process,
 * not the phone: a 32-bit APK on a 64-bit phone has no engine library either.
 */
fun canRunAiModel(): Boolean = Process.is64Bit()

/** Shown by every Download button for the model; nothing on a phone that can run it. */
@Composable
fun ModelUnsupportedNote(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.error) {
    if (canRunAiModel()) return
    Text(
        text = stringResource(R.string.ai_model_unsupported),
        style = MaterialTheme.typography.bodyMedium,
        color = color,
        modifier = modifier
    )
}

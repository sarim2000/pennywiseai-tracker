package com.pennywiseai.tracker.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.ApplicationScope
import com.pennywiseai.tracker.data.events.MascotMoment
import com.pennywiseai.tracker.data.events.MascotMoments
import com.pennywiseai.tracker.data.preferences.PrivacyPreferences
import com.pennywiseai.tracker.utils.AmountPrivacy
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The top-bar eye that hides or shows amounts app-wide ([AmountPrivacy.hidden]): crossed
 * while they're hidden, open while they're shown, so a screen of "••••" says why and every
 * screen has a way to hide them again. [PennyWiseScaffold]'s bar and [CustomTitleTopAppBar]
 * put it first in their actions; Home puts it in its own.
 */
@Composable
fun RevealAmountsAction(colors: IconButtonColors = IconButtonDefaults.iconButtonColors()) {
    val hidden = AmountPrivacy.hidden
    val setHidden = rememberSetAmountsHidden()
    // The state this frame showed, not a flip of the saved one: a double tap before the
    // eye redraws sets the same value twice, so it can't undo the first tap.
    IconButton(onClick = { setHidden(!hidden) }, colors = colors, shapes = IconButtonDefaults.shapes()) {
        Icon(
            if (hidden) Icons.Default.VisibilityOff else Icons.Default.Visibility,
            contentDescription = stringResource(if (hidden) R.string.amounts_show else R.string.amounts_hide)
        )
    }
}

/** Saves the hide choice from a click, on the app's scope so leaving the screen can't cancel it. */
@Composable
fun rememberSetAmountsHidden(): (Boolean) -> Unit {
    val context = LocalContext.current
    return remember(context) {
        { hidden ->
            val app = EntryPointAccessors.fromApplication(context.applicationContext, RevealAmountsEntryPoint::class.java)
            app.scope().launch { setAmountsHidden(app.preferences(), app.mascotMoments(), hidden) }
        }
    }
}

/**
 * Writes the same saved choice as Home's eye and the shake, and tells the Chat tab's owl the
 * same way they do. A set, not a toggle, so only the tap that changed it announces it.
 */
internal suspend fun setAmountsHidden(preferences: PrivacyPreferences, mascotMoments: MascotMoments, hidden: Boolean) {
    if (preferences.setBalanceHidden(hidden)) {
        mascotMoments.announce(if (hidden) MascotMoment.AmountsHidden else MascotMoment.AmountsShown)
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface RevealAmountsEntryPoint {
    fun preferences(): PrivacyPreferences

    fun mascotMoments(): MascotMoments

    @ApplicationScope
    fun scope(): CoroutineScope
}

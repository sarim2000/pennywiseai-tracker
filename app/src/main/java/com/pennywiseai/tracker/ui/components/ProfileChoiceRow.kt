package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R

/** Whether [ProfileChoiceRow] has anything to switch between: a chosen profile can always be left. */
fun hasProfileChoice(profileIds: Set<Long>, selected: Long?): Boolean = selected != null || profileIds.size > 1

/** Switches a page between everyone's accounts and one profile's: those in [profileIds], and the [selected] one. */
@Composable
fun ProfileChoiceRow(
    profileIds: Set<Long>,
    selected: Long?,
    onSelect: (Long?) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!hasProfileChoice(profileIds, selected)) return
    val profiles = LocalProfiles.current.filter { it.id in profileIds || it.id == selected }
    ConnectedChoiceRow(
        options = listOf(null) + profiles,
        selected = profiles.find { it.id == selected },
        onSelect = { onSelect(it?.id) },
        label = { it?.displayName() ?: stringResource(R.string.type_filter_all) },
        fillMaxWidth = false,
        modifier = modifier.horizontalScroll(rememberScrollState()),
    )
}

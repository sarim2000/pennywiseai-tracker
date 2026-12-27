package com.pennywiseai.tracker.presentation.profiles

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.entitlement.FreeTierLimits
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.presentation.paywall.UpgradeSheet
import com.pennywiseai.tracker.ui.components.ColorSwatchRow
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.components.ProfileBadge
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.components.cards.RowLabels
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.components.discardChangesGuard
import com.pennywiseai.tracker.ui.components.displayName
import com.pennywiseai.tracker.ui.text.rememberSyncedTextFieldState
import com.pennywiseai.tracker.ui.text.withCommittedText
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing

private const val MAX_NAME_LENGTH = 30

/** Personal, Business and the user's own profiles: tap one to edit it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ProfilesScreen(
    onNavigateBack: () -> Unit,
    onEditProfile: (Long) -> Unit,
    viewModel: ProfilesViewModel = hiltViewModel(),
) {
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    var showUpgrade by rememberSaveable { mutableStateOf(false) }
    PennyWiseScaffold(
        title = stringResource(R.string.profiles_title),
        navigationIcon = { BackButton(onNavigateBack) },
        revealAmountsAction = false,
        bottomBar = {
            BottomButton(stringResource(R.string.profiles_add), enabled = profiles != null) {
                if (viewModel.canAdd()) onEditProfile(-1L) else showUpgrade = true
            }
        },
    ) { padding ->
        val list = profiles
        if (list == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { LoadingIndicator() }
            return@PennyWiseScaffold
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(Dimensions.Padding.content),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            GroupedList {
                list.forEachIndexed { index, (profile, accounts) ->
                    GroupedRow(position = ListItemPosition.from(index, list.size), onClick = { onEditProfile(profile.id) }) {
                        ProfileBadge(profile, Dimensions.Icon.list)
                        RowLabels(
                            title = profile.displayName(),
                            subtitle = pluralStringResource(R.plurals.profiles_account_count, accounts, accounts),
                        )
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            modifier = Modifier.size(Dimensions.Icon.inline),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Hint(stringResource(R.string.profiles_hint))
        }
    }
    if (showUpgrade) {
        UpgradeSheet(
            onDismiss = { showUpgrade = false },
            limitReached = pluralStringResource(R.plurals.upgrade_limit_profiles, FreeTierLimits.MAX_PROFILES, FreeTierLimits.MAX_PROFILES),
        )
    }
}

/** A profile's name, colour and accounts. Added ones can be deleted; Personal and Business can't. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ProfileEditScreen(
    onNavigateBack: () -> Unit,
    viewModel: ProfileEditViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(state.done) { if (state.done) onNavigateBack() }
    val back = discardChangesGuard(state.hasUnsavedChanges, onNavigateBack)
    var askDelete by rememberSaveable { mutableStateOf(false) }
    val form = state.form
    val nameError = state.nameError.takeIf { state.showErrors }

    PennyWiseScaffold(
        title = stringResource(if (state.original == null) R.string.profile_edit_title_new else R.string.profile_edit_title_edit),
        navigationIcon = { BackButton(back) },
        actions = {
            if (state.canDelete) {
                IconButton(onClick = { askDelete = true }, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.profile_delete))
                }
            }
        },
        revealAmountsAction = false,
        bottomBar = {
            BottomButton(
                stringResource(if (state.original == null) R.string.profile_edit_create else R.string.profile_edit_save),
                enabled = !state.isLoading && !state.isSaving,
                onClick = withCommittedText { viewModel.save() },
            )
        },
    ) { padding ->
        if (state.isLoading) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { LoadingIndicator() }
            return@PennyWiseScaffold
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(Dimensions.Padding.content),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            OutlinedTextField(
                shape = RoundedField.shape,
                state = rememberSyncedTextFieldState(form.name) { v -> viewModel.update { it.copy(name = v) } },
                inputTransformation = InputTransformation.maxLength(MAX_NAME_LENGTH),
                label = { Text(stringResource(R.string.profile_edit_name)) },
                placeholder = { Text(stringResource(R.string.profile_edit_name_hint)) },
                lineLimits = TextFieldLineLimits.SingleLine,
                isError = nameError != null,
                supportingText = nameError?.let { error ->
                    {
                        Text(
                            stringResource(
                                when (error) {
                                    ProfileNameError.BLANK -> R.string.profile_edit_error_name
                                    ProfileNameError.TAKEN -> R.string.profile_edit_error_taken
                                }
                            )
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            if (state.saveFailed) {
                Text(
                    stringResource(R.string.profile_edit_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Column {
                SectionHeaderV2(title = stringResource(R.string.profile_edit_color), topSpacing = Spacing.none)
                PennyWiseCardV2(modifier = Modifier.fillMaxWidth()) {
                    ColorSwatchRow(selected = form.color, onSelect = { c -> viewModel.update { it.copy(color = c) } })
                }
            }
            if (state.accounts.isNotEmpty()) {
                Column {
                    SectionHeaderV2(title = stringResource(R.string.profile_edit_accounts), topSpacing = Spacing.none)
                    GroupedList {
                        state.accounts.forEachIndexed { index, account ->
                            // An account leaves Personal by joining another profile, so it can't be unticked here.
                            val fixed = state.isPersonal && account.accountId in state.openedForm.accounts
                            val checked = account.accountId in form.accounts
                            GroupedRow(
                                position = ListItemPosition.from(index, state.accounts.size),
                                onClick = { viewModel.toggleAccount(account.accountId) },
                                enabled = !fixed,
                                modifier = Modifier.semantics {
                                    role = Role.Checkbox
                                    toggleableState = ToggleableState(checked)
                                },
                            ) {
                                Checkbox(checked = checked, onCheckedChange = null, enabled = !fixed)
                                RowLabels(
                                    title = AccountBalanceEntity.accountLabel(
                                        account.alias?.takeIf { it.isNotBlank() } ?: account.bankName,
                                        account.accountLast4,
                                    ),
                                    subtitle = state.profiles.firstOrNull { it.id == account.profileId && it.id != state.original?.id }
                                        ?.let { stringResource(R.string.profile_edit_account_now_in, it.displayName()) },
                                )
                            }
                        }
                    }
                }
                Hint(stringResource(if (state.isPersonal) R.string.profile_edit_accounts_personal else R.string.profiles_hint))
            }
        }
    }

    if (state.rowsSetElsewhere > 0) {
        AlertDialog(
            onDismissRequest = viewModel::dismissMoveRows,
            title = { Text(stringResource(R.string.manage_accounts_reassign_title)) },
            text = { Text(pluralStringResource(R.plurals.profile_edit_move_rows, state.rowsSetElsewhere, state.rowsSetElsewhere)) },
            confirmButton = {
                TextButton(onClick = { viewModel.save(moveRows = true) }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.manage_accounts_reassign_move))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.save(moveRows = false) }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.manage_accounts_reassign_keep))
                }
            },
        )
    }

    val original = state.original
    if (askDelete && original != null) {
        AlertDialog(
            onDismissRequest = { askDelete = false },
            title = { Text(stringResource(R.string.profile_delete_title, original.displayName())) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Text(stringResource(R.string.profile_delete_message))
                    if (state.budgets > 0) Text(pluralStringResource(R.plurals.profile_delete_budgets, state.budgets, state.budgets))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        askDelete = false
                        viewModel.delete()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(R.string.profile_delete_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { askDelete = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.accounts_action_cancel))
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BackButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, shapes = IconButtonDefaults.shapes()) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.goal_back))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BottomButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = Dimensions.Elevation.bottomBar) {
        Box(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = Dimensions.Padding.content, vertical = Spacing.sm)
        ) {
            Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) { Text(text) }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = Spacing.md),
    )
}

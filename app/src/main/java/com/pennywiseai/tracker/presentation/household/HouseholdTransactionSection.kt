package com.pennywiseai.tracker.presentation.household

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.household.HouseholdSync
import com.pennywiseai.tracker.ui.components.ConnectedChoiceRow
import com.pennywiseai.tracker.ui.theme.Spacing
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Where one of my transactions stands with the household; PENDING is Ours still waiting out its delay. */
enum class HouseholdChoice { MINE, OURS, PENDING, WAITING }

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HouseholdTransactionViewModel @Inject constructor(private val sync: HouseholdSync) : ViewModel() {

    private val transaction = MutableStateFlow<TransactionEntity?>(null)

    fun setTransaction(txn: TransactionEntity?) {
        transaction.value = txn
    }

    /**
     * Null hides the toggle: no active household (none, stopped, left, paused), or a transaction that
     * can't go to one (not spend, deleted, or SMS-derived on a build that doesn't share those).
     */
    val choice: StateFlow<HouseholdChoice?> = combine(sync.observeHousehold(), transaction) { hh, txn -> hh to txn }
        .flatMapLatest { (hh, txn) ->
            if (hh == null || hh.syncStopped != null || hh.epoch == 0L || txn == null || txn.isDeleted ||
                (txn.transactionType != TransactionType.EXPENSE && txn.transactionType != TransactionType.CREDIT) || !sync.canShare(txn.smsBody, txn.smsSender)
            ) {
                return@flatMapLatest flowOf(null)
            }
            combine(sync.observeMembers(hh.id), sync.observeTransactionStatus(txn.id), sync.observePaused(hh.id)) { members, s, paused ->
                when {
                    paused || members.find { it.uid == hh.myMemberUid }?.leftAt != null -> null
                    s.choice == false -> HouseholdChoice.MINE
                    s.held -> HouseholdChoice.WAITING
                    s.pending -> HouseholdChoice.PENDING
                    s.choice == true || s.shared -> HouseholdChoice.OURS
                    else -> HouseholdChoice.MINE
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun choose(ours: Boolean) {
        val id = transaction.value?.id ?: return
        viewModelScope.launch(Dispatchers.IO) { sync.setChoice(id, ours) }
    }
}

/** "Household: Mine / Ours" on the transaction screen, while a household is active. Draws nothing otherwise. */
@Composable
fun HouseholdTransactionSection(viewModel: HouseholdTransactionViewModel, modifier: Modifier = Modifier) {
    val choice by viewModel.choice.collectAsStateWithLifecycle()
    val current = choice ?: return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(
            stringResource(R.string.household_txn_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() }
        )
        // Waiting ("ask me") has neither selected: the tap is the choice.
        ConnectedChoiceRow<HouseholdChoice?>(
            options = listOf(HouseholdChoice.MINE, HouseholdChoice.OURS),
            selected = when (current) {
                HouseholdChoice.WAITING -> null
                HouseholdChoice.PENDING -> HouseholdChoice.OURS
                else -> current
            },
            onSelect = { viewModel.choose(it == HouseholdChoice.OURS) },
            label = { stringResource(if (it == HouseholdChoice.OURS) R.string.household_txn_ours else R.string.household_txn_mine) }
        )
        Text(
            stringResource(
                when (current) {
                    HouseholdChoice.MINE -> R.string.household_txn_mine_body
                    HouseholdChoice.OURS -> R.string.household_txn_ours_body
                    HouseholdChoice.PENDING -> R.string.household_txn_pending_body
                    HouseholdChoice.WAITING -> R.string.household_txn_waiting_body
                }
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

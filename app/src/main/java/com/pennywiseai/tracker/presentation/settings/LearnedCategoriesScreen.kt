package com.pennywiseai.tracker.presentation.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.MerchantMappingEntity
import com.pennywiseai.tracker.data.repository.MerchantMappingRepository
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.theme.Spacing
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The merchant -> category pairs PennyWise learned from the user's own edits
 * (#1144). Smart Rules only lists rules the user wrote, so these were
 * invisible; removing one stops future transactions from that merchant getting
 * the category. Past transactions keep the category they have.
 */
@HiltViewModel
class LearnedCategoriesViewModel @Inject constructor(
    private val repository: MerchantMappingRepository
) : ViewModel() {
    val mappings: StateFlow<List<MerchantMappingEntity>?> = repository.getAllMappings()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun remove(merchantName: String) {
        viewModelScope.launch { repository.removeMapping(merchantName) }
    }
}

@Composable
fun LearnedCategoriesScreen(
    onNavigateBack: () -> Unit,
    viewModel: LearnedCategoriesViewModel = hiltViewModel()
) {
    val mappings by viewModel.mappings.collectAsStateWithLifecycle()
    PennyWiseScaffold(
        title = stringResource(R.string.learned_categories_title),
        navigationIcon = {
            IconButton(onClick = onNavigateBack, shapes = IconButtonDefaults.shapes()) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back))
            }
        }
    ) { innerPadding ->
        val list = mappings ?: return@PennyWiseScaffold
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.Layout.groupedListGap)
        ) {
            item {
                Text(
                    text = stringResource(
                        if (list.isEmpty()) R.string.learned_categories_empty else R.string.learned_categories_intro
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = Spacing.md)
                )
            }
            itemsIndexed(list, key = { _, m -> m.merchantName }) { index, mapping ->
                GroupedRow(position = ListItemPosition.from(index, list.size)) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(mapping.merchantName, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            categoryLabel(mapping.category),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = { viewModel.remove(mapping.merchantName) },
                        shapes = IconButtonDefaults.shapes()
                    ) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = stringResource(
                                R.string.learned_categories_remove,
                                mapping.merchantName
                            )
                        )
                    }
                }
            }
        }
    }
}

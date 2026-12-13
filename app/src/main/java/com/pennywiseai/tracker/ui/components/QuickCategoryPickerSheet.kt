package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing

/**
 * Modal bottom-sheet picker for changing a transaction's category. Used both
 * from the transactions list (long-press / overflow) and from the txn-alert
 * notification's "More categories…" action (#303). Shared so the in-app and
 * notification flows present identical UI.
 *
 * @param currentCategory The transaction's current category name — gets a
 *  check-mark and bold weight so the user sees what they're overriding.
 * @param categories Flat, already-ordered list of selectable categories.
 * @param onCategorySelected Fired with the chosen category name; caller is
 *  responsible for persisting and dismissing.
 * @param onDismiss Called when the user dismisses the sheet without picking.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun QuickCategoryPickerSheet(
    currentCategory: String,
    categories: List<CategoryEntity>,
    onCategorySelected: (String) -> Unit,
    onDismiss: () -> Unit,
    // Optional inline tagging (notification "More…" flow, #696). When
    // [onTagsChanged] is non-null a Tags section is shown above the category
    // list; each add/remove commits immediately, so the user can tag without
    // also picking a category. In-app call sites omit these and see no change.
    tagSuggestions: List<String> = emptyList(),
    initialTags: List<String> = emptyList(),
    onTagsChanged: ((List<String>) -> Unit)? = null,
    // Notification picker only: a "2 of 3" beside the title while walking the
    // recap's unsorted rows, and a "Not an expense" row that drops the
    // transaction from totals ([onExclude] persists and dismisses).
    progress: String? = null,
    // Notification picker only: which transaction this is ("Merchant · JD21"),
    // in place of the generic title — from the recap there's no alert beside it.
    subject: String? = null,
    excludeLabel: String? = null,
    onExclude: (() -> Unit)? = null,
    autoApplyMerchant: String? = null,
    onCategorySelectedWithAutoApply: ((String, Boolean) -> Unit)? = null,
    onSplitSelected: (() -> Unit)? = null,
    isSplit: Boolean = false
) {
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    var autoApply by remember { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        if (onTagsChanged != null) {
            var tags by remember(initialTags) { mutableStateOf(initialTags) }
            TagInputField(
                selectedTags = tags,
                allTags = tagSuggestions,
                onAddTag = { name ->
                    if (name !in tags) {
                        tags = tags + name
                        onTagsChanged(tags)
                    }
                },
                onRemoveTag = { name ->
                    tags = tags - name
                    onTagsChanged(tags)
                },
                modifier = Modifier.padding(
                    start = Dimensions.Padding.content,
                    end = Dimensions.Padding.content,
                    bottom = Spacing.sm
                )
            )
            HorizontalDivider(
                modifier = Modifier.padding(
                    horizontal = Dimensions.Padding.content,
                    vertical = Spacing.xs
                )
            )
        }
        // Top bar with close icon and title matching reference 3.png
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onDismiss) {
                Icon(Icons.Default.Close, contentDescription = "Close")
            }
            Spacer(modifier = Modifier.width(Spacing.xs))
            Text(
                text = subject ?: stringResource(R.string.quick_category_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (progress != null) {
                Text(
                    text = progress,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (!autoApplyMerchant.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { autoApply = !autoApply }
                    .padding(horizontal = Dimensions.Padding.content, vertical = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Checkbox(
                    checked = autoApply,
                    onCheckedChange = { autoApply = it }
                )
                Text(
                    text = stringResource(R.string.quick_category_auto_apply_all, autoApplyMerchant),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        if (onExclude != null && excludeLabel != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Dimensions.Padding.content, vertical = Spacing.xs)
                    .clickable(onClick = onExclude),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.md)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.VisibilityOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = excludeLabel,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 3-column category grid matching reference 3.png and 4.png
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = Spacing.md)
        ) {
            items(categories, key = { it.id }) { category ->
                val selected = !isSplit && currentCategory.equals(category.name, ignoreCase = true)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (selected) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            else Color.Transparent
                        )
                        .clickable {
                            if (onCategorySelectedWithAutoApply != null) {
                                onCategorySelectedWithAutoApply(category.name, autoApply)
                            } else {
                                onCategorySelected(category.name)
                            }
                        }
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    val categoryColor = com.pennywiseai.tracker.ui.icons.CategoryMapping.colorFor(category.name, category.color)
                    val isLightBg = remember(categoryColor) {
                        runCatching {
                            androidx.core.graphics.ColorUtils.calculateLuminance(categoryColor.toArgb()) > 0.5
                        }.getOrDefault(false)
                    }
                    val contentColor = if (isLightBg) Color.Black else Color.White

                    // Colored badge matching transaction rows (Cookie9Sided shape)
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(MaterialShapes.Cookie9Sided.toShape())
                            .background(categoryColor)
                            .padding(8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val emoji = category.icon?.takeIf { it.isNotBlank() }
                            ?: com.pennywiseai.tracker.ui.icons.CategoryMapping.emojiFor(category.name)
                        val builtinInfo = com.pennywiseai.tracker.ui.icons.CategoryMapping.categories[category.name]
                        if (emoji != null) {
                            EmojiGlyph(emoji = emoji, box = 24.dp, color = contentColor)
                        } else if (builtinInfo != null) {
                            Icon(
                                imageVector = builtinInfo.icon,
                                contentDescription = categoryLabel(category.name),
                                tint = contentColor,
                                modifier = Modifier.size(24.dp)
                            )
                        } else {
                            val letter = category.name.trim().firstOrNull()?.uppercase() ?: "?"
                            Text(
                                text = letter,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = contentColor
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = categoryLabel(category.name),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 2.dp)
                    )

                    if (selected) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .width(20.dp)
                                .height(3.dp)
                                .background(MaterialTheme.colorScheme.primary, CircleShape)
                        )
                    } else {
                        Spacer(modifier = Modifier.height(7.dp))
                    }
                }
            }

            if (onSplitSelected != null) {
                item(key = "split_category_item") {
                    val selected = isSplit
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (selected) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                else Color.Transparent
                            )
                            .clickable {
                                onSplitSelected()
                            }
                            .padding(horizontal = 4.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        val splitColor = Color(0xFFD49B24)
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(splitColor)
                                .padding(8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.CallSplit,
                                contentDescription = stringResource(R.string.split_editor_title),
                                tint = Color.White,
                                modifier = Modifier.size(24.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        Text(
                            text = stringResource(R.string.split_editor_title),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 2.dp)
                        )

                        if (selected) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Box(
                                modifier = Modifier
                                    .width(20.dp)
                                    .height(3.dp)
                                    .background(MaterialTheme.colorScheme.primary, CircleShape)
                            )
                        } else {
                            Spacer(modifier = Modifier.height(7.dp))
                        }
                    }
                }
            }
        }
    }
}

/**
 * Convenience overload for call sites that already have a TransactionEntity
 * in hand (e.g. TransactionsScreen). Delegates to the form above using the
 * transaction's current category.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun QuickCategoryPickerSheet(
    transaction: TransactionEntity,
    categories: List<CategoryEntity>,
    onCategorySelected: (category: String, autoApplyToAll: Boolean) -> Unit,
    onDismiss: () -> Unit,
    onSplitSelected: (() -> Unit)? = null,
    isSplit: Boolean = false
) = QuickCategoryPickerSheet(
    currentCategory = transaction.category,
    categories = categories.forTransactionType(transaction.transactionType),
    onCategorySelected = { onCategorySelected(it, false) },
    onCategorySelectedWithAutoApply = onCategorySelected,
    autoApplyMerchant = transaction.merchantName,
    onDismiss = onDismiss,
    onSplitSelected = onSplitSelected,
    isSplit = isSplit
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun QuickCategoryPickerSheet(
    transaction: TransactionEntity,
    categories: List<CategoryEntity>,
    onCategorySelected: (String) -> Unit,
    onDismiss: () -> Unit,
    onSplitSelected: (() -> Unit)? = null,
    isSplit: Boolean = false
) = QuickCategoryPickerSheet(
    transaction = transaction,
    categories = categories,
    onCategorySelected = { cat, _ -> onCategorySelected(cat) },
    onDismiss = onDismiss,
    onSplitSelected = onSplitSelected,
    isSplit = isSplit
)

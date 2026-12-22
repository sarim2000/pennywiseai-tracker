package com.pennywiseai.tracker.presentation.categories

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.ui.components.CategoryAvatar
import com.pennywiseai.tracker.ui.components.CategoryDeleteConfirmDialog
import com.pennywiseai.tracker.ui.components.CategoryEditDialog
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.ui.effects.rememberOverscrollFlingBehavior
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.readableOn
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoriesScreen(
    onNavigateBack: () -> Unit,
    viewModel: CategoriesViewModel = hiltViewModel()
) {
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val showAddEditDialog by viewModel.showAddEditDialog.collectAsStateWithLifecycle()
    val editingCategory by viewModel.editingCategory.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val saveError by viewModel.saveError.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    // A swiped row asks first, like the edit sheet's Delete.
    var pendingDelete by remember { mutableStateOf<CategoryEntity?>(null) }
    val scope = rememberCoroutineScope()

    // Show snackbar messages
    val snackbarText = snackbarMessage?.asString()
    LaunchedEffect(snackbarMessage) {
        snackbarText?.let {
            scope.launch {
                snackbarHostState.showSnackbar(it)
                viewModel.clearSnackbarMessage()
            }
        }
    }

    // Group categories by type
    val expenseCategories = categories.filter { !it.isIncome }
    val incomeCategories = categories.filter { it.isIncome }

    val scrollBehaviorSmall = TopAppBarDefaults.pinnedScrollBehavior()
    val scrollBehaviorLarge = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val hazeState = remember { HazeState() }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehaviorLarge.nestedScrollConnection),
        containerColor = Color.Transparent,
        topBar = {
            CustomTitleTopAppBar(
                revealAmountsAction = false, // shows no amounts
                scrollBehaviorSmall = scrollBehaviorSmall,
                scrollBehaviorLarge = scrollBehaviorLarge,
                title = stringResource(R.string.categories_title),
                hasBackButton = true,
                navigationContent = {
                    IconButton(onClick = onNavigateBack, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.categories_back))
                    }
                },
                hazeState = hazeState
            )
        },
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(data, shape = MaterialTheme.shapes.large)
            }
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { viewModel.showAddDialog() },
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            ) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.categories_add))
            }
        }
    ) { paddingValues ->
        val lazyListState = rememberLazyListState()
        LazyColumn(
            state = lazyListState,
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(hazeState)
                .background(MaterialTheme.colorScheme.background)
                .overScrollVertical(),
            contentPadding = PaddingValues(
                start = Dimensions.Padding.content,
                end = Dimensions.Padding.content,
                top = Dimensions.Padding.content + paddingValues.calculateTopPadding(),
                bottom = 100.dp // Space for FAB
            ),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
            flingBehavior = rememberOverscrollFlingBehavior { lazyListState }
        ) {
            // Expense Categories Section
            if (expenseCategories.isNotEmpty()) {
                item {
                    SectionHeaderV2(title = stringResource(R.string.categories_expense_section))
                }

                items(
                    items = expenseCategories,
                    key = { it.id }
                ) { category ->
                    // Sub-categories sit indented under their parent (#374).
                    Box(modifier = Modifier.animateItem().padding(start = if (category.parentId != null) Spacing.lg else Spacing.none)) {
                        SwipeableCategoryItem(
                            category = category,
                            onEdit = { viewModel.showEditDialog(category) },
                            onDelete = { pendingDelete = category },
                            onToggleHidden = { viewModel.toggleCategoryHidden(category.id) }
                        )
                    }
                }
            }

            // Income Categories Section
            if (incomeCategories.isNotEmpty()) {
                item {
                    SectionHeaderV2(title = stringResource(R.string.categories_income_section))
                }

                items(
                    items = incomeCategories,
                    key = { it.id }
                ) { category ->
                    Box(modifier = Modifier.animateItem().padding(start = if (category.parentId != null) Spacing.lg else Spacing.none)) {
                        SwipeableCategoryItem(
                            category = category,
                            onEdit = { viewModel.showEditDialog(category) },
                            onDelete = { pendingDelete = category },
                            onToggleHidden = { viewModel.toggleCategoryHidden(category.id) }
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { cat ->
        CategoryDeleteConfirmDialog(
            category = cat,
            hasSubCategories = categories.any { it.parentId == cat.id },
            onConfirm = {
                viewModel.deleteCategory(cat)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null }
        )
    }

    // Add/Edit Dialog
    if (showAddEditDialog) {
        CategoryEditDialog(
            category = editingCategory,
            // A built-in keeps its type and stays top-level; only name/colour/icon change.
            lockType = editingCategory?.isSystem == true,
            parentOptions = if (editingCategory?.isSystem == true) emptyList() else categories,
            onDismiss = { viewModel.hideDialog() },
            onSave = { name, color, isIncome, icon, parentId ->
                viewModel.saveCategory(name, color, isIncome, icon, parentId)
            },
            onDelete = editingCategory?.let { cat ->
                {
                    viewModel.deleteCategory(cat)
                    viewModel.hideDialog()
                }
            },
            saveError = saveError?.asString()
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableCategoryItem(
    category: CategoryEntity,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onToggleHidden: () -> Unit
) {
    // Only EndToStart has an anchor, and only for non-system categories, so any dismiss is a delete.
    // Not rememberSaveable: a restored row (e.g. after Undo) must start at rest, or onDismiss re-fires.
    val threshold = SwipeToDismissBoxDefaults.positionalThreshold
    val dismissState = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, threshold) }
    val scope = rememberCoroutineScope()
    // M3 re-runs onDismiss whenever the lambda changes while dismissed, so keep it stable.
    // The row slides back while the confirm asks; a confirmed delete removes it.
    val currentOnDelete by rememberUpdatedState(onDelete)
    val onDismiss = remember {
        { _: SwipeToDismissBoxValue ->
            currentOnDelete()
            scope.launch { dismissState.reset() }
            Unit
        }
    }

    SwipeToDismissBox(
        state = dismissState,
        onDismiss = onDismiss,
        backgroundContent = {
            if (!category.isSystem) {
                val color by animateColorAsState(
                    when (dismissState.targetValue) {
                        SwipeToDismissBoxValue.EndToStart -> MaterialTheme.colorScheme.error
                        else -> Color.Transparent
                    },
                    animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                    label = "background color"
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(color)
                        .padding(horizontal = Dimensions.Padding.content),
                    contentAlignment = Alignment.CenterEnd
                ) {
                    if (dismissState.targetValue == SwipeToDismissBoxValue.EndToStart) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = stringResource(R.string.categories_action_delete),
                            tint = MaterialTheme.colorScheme.onError
                        )
                    }
                }
            }
        },
        content = {
            CategoryItem(
                category = category,
                onClick = onEdit,
                onToggleHidden = onToggleHidden
            )
        },
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = !category.isSystem
    )
}

@Composable
private fun CategoryItem(
    category: CategoryEntity,
    onClick: (() -> Unit)?,
    onToggleHidden: () -> Unit = {}
) {
    PennyWiseCardV2(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        contentPadding = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Dimensions.Padding.content),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Category icon and name. A hidden one's name is dimmed so it reads as tucked
            // away, but only as far as it still reads; the controls stay at full strength.
            val ink = LocalContentColor.current
            val card = MaterialTheme.colorScheme.surfaceContainerLow
            val hiddenInk = remember(ink, card) { hiddenCategoryInk(ink, card) }
            CategoryAvatar(category = category)
            CompositionLocalProvider(LocalContentColor provides if (category.isHidden) hiddenInk else ink) {
                Text(
                    text = categoryLabel(category.name),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = Spacing.md)
                )
            }

            // Hide / unhide toggle — available for every category, including
            // system defaults (the whole point of #736).
            IconButton(onClick = onToggleHidden, shapes = IconButtonDefaults.shapes()) {
                Icon(
                    imageVector = if (category.isHidden) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = stringResource(
                        if (category.isHidden) R.string.categories_show_category else R.string.categories_hide_category
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(Dimensions.Icon.medium)
                )
            }

            // System badge
            if (category.isSystem) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.padding(start = Spacing.sm)
                ) {
                    Text(
                        text = stringResource(R.string.categories_system_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(
                            horizontal = Spacing.sm,
                            vertical = Spacing.xs
                        )
                    )
                }
            } else {
                // Edit icon for non-system categories
                Icon(
                    Icons.Default.Edit,
                    contentDescription = stringResource(R.string.categories_action_edit),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(Dimensions.Icon.medium)
                        .padding(start = Spacing.sm)
                )
            }
        }
    }
}

/**
 * A hidden category's name: [ink] faded toward the [card], but never under 4.5:1 there.
 * A flat 55% fade fell to 2.5:1 in Rosé Pine light; this keeps the dimming wherever the
 * ink has contrast to spare and stops at the text floor.
 */
internal fun hiddenCategoryInk(ink: Color, card: Color): Color =
    ink.copy(alpha = Dimensions.Alpha.medium).compositeOver(card).readableOn(listOf(card))

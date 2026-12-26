package com.pennywiseai.tracker.presentation.categories

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.ApplicationScope
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.builtinKey
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.ui.UiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

@HiltViewModel
class CategoriesViewModel @Inject constructor(
    private val categoryRepository: CategoryRepository,
    // The hide/unhide write outlives this screen on purpose — see
    // [toggleCategoryHidden].
    @ApplicationScope private val applicationScope: CoroutineScope
) : ViewModel() {

    // Categories list
    val categories: StateFlow<List<CategoryEntity>> = categoryRepository.getAllCategories()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    // Dialog states
    private val _showAddEditDialog = MutableStateFlow(false)
    val showAddEditDialog: StateFlow<Boolean> = _showAddEditDialog.asStateFlow()

    private val _editingCategory = MutableStateFlow<CategoryEntity?>(null)
    val editingCategory: StateFlow<CategoryEntity?> = _editingCategory.asStateFlow()

    // Snackbar message
    private val _snackbarMessage = MutableStateFlow<UiText?>(null)
    val snackbarMessage: StateFlow<UiText?> = _snackbarMessage.asStateFlow()

    // Why the last Save didn't land. Shown on the editor's name field: a snackbar
    // would sit behind the full-height sheet.
    private val _saveError = MutableStateFlow<UiText?>(null)
    val saveError: StateFlow<UiText?> = _saveError.asStateFlow()

    fun showAddDialog() {
        _saveError.value = null
        _editingCategory.value = null
        _showAddEditDialog.value = true
    }

    fun showEditDialog(category: CategoryEntity) {
        // Built-ins can be renamed and restyled too (#823); the dialog locks their
        // type and parent, and they still can't be deleted.
        _saveError.value = null
        _editingCategory.value = category
        _showAddEditDialog.value = true
    }

    fun hideDialog() {
        _showAddEditDialog.value = false
        _editingCategory.value = null
    }

    fun saveCategory(
        name: String,
        color: String,
        isIncome: Boolean,
        icon: String? = null,
        parentId: Long? = null
    ) {
        viewModelScope.launch {
            _saveError.value = null
            try {
                val editingCat = _editingCategory.value

                if (editingCat != null) {
                    // Renaming onto another category's name would merge two
                    // categories' transactions silently; refuse it.
                    val clash = categoryRepository.getCategoryByName(name)
                    if (clash != null && clash.id != editingCat.id) {
                        _saveError.value = UiText.Res(R.string.categories_msg_already_exists, listOf(name))
                        return@launch
                    }
                    categoryRepository.updateCategory(
                        editingCat.copy(
                            name = name,
                            color = color,
                            isIncome = if (editingCat.isSystem) editingCat.isIncome else isIncome,
                            // Pin the built-in's identity before its name changes (#823).
                            systemName = editingCat.builtinKey,
                            icon = icon,
                            parentId = if (editingCat.isSystem) editingCat.parentId else parentId
                        ),
                        previousName = editingCat.name
                    )
                    _snackbarMessage.value = UiText.Res(R.string.categories_msg_updated)
                } else {
                    // Check if category already exists
                    if (categoryRepository.categoryExists(name)) {
                        _saveError.value = UiText.Res(R.string.categories_msg_already_exists, listOf(name))
                        return@launch
                    }

                    // Create new category
                    categoryRepository.createCategory(
                        name = name,
                        color = color,
                        isIncome = isIncome,
                        icon = icon,
                        parentId = parentId
                    )
                    _snackbarMessage.value = UiText.Res(R.string.categories_msg_created)
                }

                hideDialog()
            } catch (e: Exception) {
                android.util.Log.e("CategoriesViewModel", "Saving the category failed", e)
                _saveError.value = UiText.Res(R.string.categories_msg_save_failed)
            }
        }
    }

    fun deleteCategory(category: CategoryEntity) {
        if (category.isSystem) {
            _snackbarMessage.value = UiText.Res(R.string.categories_msg_system_not_deletable)
            return
        }

        viewModelScope.launch {
            try {
                val deleted = categoryRepository.deleteCategory(category.id)
                if (deleted) {
                    _snackbarMessage.value = UiText.Res(R.string.categories_msg_deleted)
                } else {
                    _snackbarMessage.value = UiText.Res(R.string.categories_msg_cannot_delete)
                }
            } catch (e: Exception) {
                android.util.Log.e("CategoriesViewModel", "Deleting the category failed", e)
                _snackbarMessage.value = UiText.Res(R.string.categories_msg_delete_failed)
            }
        }
    }

    // One lock per category, so taps on the same row are applied one after
    // another instead of overlapping. Dropping a tap instead would lose it: two
    // quick taps have to land as two flips, or the row ends up in the opposite
    // state from what the user last asked for. Touched only from the main thread.
    private val toggleLocks = mutableMapOf<Long, Mutex>()

    /**
     * Hide or unhide a category (#736). Unlike delete, this is allowed for system
     * (default) categories — hiding is the safe way to tuck away an unused default:
     * the row stays in the DB so existing transactions keep their category, it's just
     * removed from the pickers.
     *
     * Takes only the id: the new value is worked out by the database, not by the
     * caller. The screen can only hold a snapshot of the row, and between a write
     * landing and the Room Flow reaching Compose that snapshot is stale — a
     * second tap in that window would ask for the same value again, so a quick
     * hide-then-show left the category hidden.
     *
     * Every tap flips the row exactly once. Taps on the same category queue
     * behind each other rather than being discarded, so two quick taps land as
     * two flips and the row ends up where the user's last tap asked for.
     *
     * Runs on the application scope, not [viewModelScope]: tapping twice and
     * immediately leaving the screen would otherwise clear the ViewModel and
     * cancel the queued second flip, persisting the opposite of what the user
     * last asked for.
     */
    fun toggleCategoryHidden(categoryId: Long) {
        val lock = toggleLocks.getOrPut(categoryId) { Mutex() }
        applicationScope.launch {
            lock.withLock {
                try {
                    val updated = categoryRepository.toggleCategoryHidden(categoryId)
                    if (updated != null) {
                        _snackbarMessage.value =
                            UiText.Res(
                                if (updated.isHidden) R.string.categories_msg_hidden else R.string.categories_msg_shown,
                                listOf(UiText.category(updated.name))
                            )
                    }
                } catch (e: Exception) {
                    android.util.Log.e("CategoriesViewModel", "Hiding or showing the category failed", e)
                    _snackbarMessage.value = UiText.Res(R.string.categories_msg_update_failed)
                }
            }
        }
    }

    fun clearSnackbarMessage() {
        _snackbarMessage.value = null
    }
}

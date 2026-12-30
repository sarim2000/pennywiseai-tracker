package com.pennywiseai.tracker.navigation

import androidx.compose.runtime.Composable
import com.pennywiseai.tracker.ui.components.BackButton
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.icons.categoryLabel

/**
 * `LearnedCategoriesScreen` (in :feature:learnedcategories) with the app's scaffold,
 * rows and labels. Called by its full name, as the nav host did, so `navigation` adds
 * no import of `presentation.settings` (which imports `navigation` for its routes).
 */
@Composable
fun LearnedCategoriesEntry(onNavigateBack: () -> Unit) {
    com.pennywiseai.tracker.presentation.settings.LearnedCategoriesScreen(
        scaffold = { title, content ->
            PennyWiseScaffold(
                revealAmountsAction = false, // shows no amounts
                title = title,
                navigationIcon = {
                    BackButton(onNavigateBack)
                },
                content = content,
            )
        },
        groupedRow = { index, size, modifier, content ->
            GroupedRow(position = ListItemPosition.from(index, size), modifier = modifier, content = content)
        },
        categoryLabel = { categoryLabel(it) },
    )
}

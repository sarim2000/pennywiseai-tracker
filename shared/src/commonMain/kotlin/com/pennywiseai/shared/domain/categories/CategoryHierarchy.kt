package com.pennywiseai.shared.domain.categories

import com.pennywiseai.shared.SharedCategoryItem

object CategoryHierarchy {
    fun parents(categories: List<SharedCategoryItem>): Map<String, String> {
        val byId = categories.associateBy { it.id }
        return categories.mapNotNull { child ->
            val parent = child.parentId?.let(byId::get) ?: return@mapNotNull null
            if (child.isSystem || parent.parentId != null || parent.isIncome != child.isIncome) return@mapNotNull null
            child.name to parent.name
        }.toMap()
    }

    /** Bounds filters to the requested category and its immediate children. */
    fun includes(category: String, selection: String, parents: Map<String, String>): Boolean =
        category == selection || parents[category] == selection

    /** An explicit child budget line takes precedence over its parent's line. */
    fun budgetLine(category: String, selected: Set<String>, parents: Map<String, String>): String? {
        if (category in selected) return category
        val root = parents[category] ?: category
        return root.takeIf { selected.isEmpty() || it in selected }
    }
}

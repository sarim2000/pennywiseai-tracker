package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.icons.CategoryIconLibrary
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import kotlinx.coroutines.flow.first

/**
 * Full-screen "Choose an icon" picker for a category: a searchable grid of
 * [CategoryIconLibrary] icons, with a field at the top for any emoji from the
 * keyboard's own picker (#760). [onPick] gets the value to store in
 * `CategoryEntity.icon`; picking closes the picker.
 */
@Composable
fun CategoryIconPickerDialog(
    selected: String?,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        // Edge to edge, the dialog's own window draws the bars: match their icons to the surface.
        val view = LocalView.current
        val lightBars = MaterialTheme.colorScheme.surface.luminance() > 0.5f
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = lightBars
                    isAppearanceLightNavigationBars = lightBars
                }
            }
        }
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            CategoryIconPickerContent(selected = selected, onPick = onPick, onDismiss = onDismiss)
        }
    }
}

@Composable
private fun CategoryIconPickerContent(
    selected: String?,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val searchState = rememberTextFieldState()
    val query = searchState.text.toString().trim()

    // Labels resolved once per locale, so the filter below reads plain strings.
    val resources = LocalContext.current.resources
    val configuration = LocalConfiguration.current
    val labels = remember(configuration) {
        CategoryIconLibrary.sections.flatMap { it.icons }.associate { it.key to resources.getString(it.label) }
    }
    val sectionTitles = remember(configuration) {
        CategoryIconLibrary.sections.associate { it.title to resources.getString(it.title) }
    }
    val sections = remember(query, labels) {
        if (query.isEmpty()) {
            CategoryIconLibrary.sections
        } else {
            CategoryIconLibrary.sections.mapNotNull { section ->
                // A section's name finds all of it ("food"); otherwise match each icon's
                // label, or its English key so an English search works in any language.
                val sectionMatch = sectionTitles.getValue(section.title).contains(query, ignoreCase = true)
                val icons = if (sectionMatch) {
                    section.icons
                } else {
                    section.icons.filter {
                        labels.getValue(it.key).contains(query, ignoreCase = true) ||
                            it.key.contains(query, ignoreCase = true) ||
                            it.key.replace('_', ' ').contains(query, ignoreCase = true)
                    }
                }
                icons.takeIf { it.isNotEmpty() }?.let { section.copy(icons = it) }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.xs, vertical = Spacing.xs)
        ) {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.CenterStart),
                shapes = IconButtonDefaults.shapes()
            ) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.category_icon_close))
            }
            Text(
                text = stringResource(R.string.category_icon_picker_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.Center)
                    .semantics { heading() }
            )
        }

        TextField(
            state = searchState,
            placeholder = { Text(stringResource(R.string.category_icon_search)) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(onClick = { searchState.clearText() }, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.category_icon_clear_search))
                    }
                }
            } else null,
            lineLimits = TextFieldLineLimits.SingleLine,
            shape = CircleShape,
            colors = pickerFieldColors(),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimensions.Padding.content)
        )

        LazyVerticalGrid(
            columns = GridCells.Adaptive(Dimensions.Component.iconPickerCell),
            contentPadding = PaddingValues(
                start = Dimensions.Padding.content,
                end = Dimensions.Padding.content,
                top = Spacing.md,
                bottom = Spacing.Layout.scrollBottomPadding
            ),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
            modifier = Modifier.fillMaxSize()
        ) {
            if (query.isEmpty()) {
                item(key = "emoji", span = { GridItemSpan(maxLineSpan) }) {
                    EmojiEntry(onPick = onPick)
                }
            }
            sections.forEach { section ->
                item(key = "section-${section.title}", span = { GridItemSpan(maxLineSpan) }) {
                    SectionHeader(sectionTitles.getValue(section.title), Modifier.animateItem())
                }
                items(section.icons, key = { "icon-${it.key}" }) { icon ->
                    IconTile(
                        icon = icon,
                        label = labels.getValue(icon.key),
                        selected = selected == icon.stored,
                        onClick = { onPick(icon.stored) },
                        // Tiles slide into place as a search narrows the grid.
                        modifier = Modifier.animateItem()
                    )
                }
            }
            if (sections.isEmpty()) {
                item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        text = stringResource(R.string.category_icon_no_results, query),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = Spacing.xl)
                    )
                }
            }
        }
    }
}

/**
 * Any emoji from the keyboard's own picker; typing one picks it. Starts empty
 * (the dialog shows the current icon), so every emoji typed is a new pick.
 */
@Composable
private fun EmojiEntry(onPick: (String) -> Unit) {
    val state = rememberTextFieldState()
    LaunchedEffect(state) {
        onPick(snapshotFlow { state.text.toString() }.first { it.isNotEmpty() })
    }
    Column {
        SectionHeader(stringResource(R.string.category_icon_section_emoji))
        Spacer(Modifier.height(Spacing.Layout.headerToContent))
        TextField(
            state = state,
            inputTransformation = singleEmojiInput,
            placeholder = { Text(stringResource(R.string.category_edit_icon_placeholder)) },
            leadingIcon = { Icon(Icons.Default.EmojiEmotions, contentDescription = null) },
            trailingIcon = if (state.text.isNotEmpty()) {
                {
                    IconButton(onClick = { state.clearText() }, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.category_edit_clear_icon))
                    }
                }
            } else null,
            lineLimits = TextFieldLineLimits.SingleLine,
            shape = MaterialTheme.shapes.large,
            colors = pickerFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun SectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier
            .fillMaxWidth()
            .semantics { heading() }
    )
}

@Composable
private fun IconTile(
    icon: CategoryIconLibrary.PickableIcon,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val tileShape = MaterialTheme.shapes.large
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(Dimensions.Component.iconPickerTile)
                .clip(tileShape)
                .background(if (selected) colors.primaryContainer else colors.surfaceContainerHigh)
                .then(if (selected) Modifier.border(Spacing.xxs, colors.primary, tileShape) else Modifier)
        ) {
            Icon(
                imageVector = icon.vector,
                contentDescription = null,
                tint = if (selected) colors.onPrimaryContainer else colors.onSurface,
                modifier = Modifier.size(Dimensions.Icon.medium)
            )
        }
        Spacer(Modifier.height(Spacing.xs))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) colors.onSurface else colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun pickerFieldColors() = TextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent
)

/** Keeps an icon field to one emoji: see [lastEmoji]. An edit that leaves none is undone. */
internal val singleEmojiInput = InputTransformation {
    val typed = toString()
    val kept = lastEmoji(typed)
    if (kept == null) {
        revertAllChanges()
    } else if (kept != typed) {
        replace(0, length, kept)
    }
}

/**
 * The last user-perceived character of [text], or null if it isn't an emoji.
 * A multi-codepoint emoji survives; a second one replaces it; plain letters
 * and punctuation are rejected so the field can't save "c" as an icon.
 */
internal fun lastEmoji(text: String): String? {
    if (text.isEmpty()) return ""
    val it = java.text.BreakIterator.getCharacterInstance()
    it.setText(text)
    val end = it.last()
    val start = it.previous()
    val grapheme = if (start < 0) text else text.substring(start, end)
    return grapheme.takeIf { g -> g.codePoints().anyMatch(::isEmojiCodePoint) }
}

/**
 * The emoji blocks, without a full emoji table. A bare lower bound would also
 * pass CJK, kana and Hangul, and typing one letter would pick it as an icon.
 * The emoji presentation selector and the keycap mark catch text symbols the
 * keyboard sends as emoji (❤️, ©️, 1️⃣).
 */
private fun isEmojiCodePoint(cp: Int): Boolean =
    cp in 0x1F000..0x1FAFF || // pictographs, emoticons, transport, flags, supplemental
        cp in 0x2600..0x27BF || // misc symbols, dingbats
        cp in 0x2300..0x23FF || // ⌚ ⏰ ⏳
        cp in 0x25FD..0x25FE || // ◽ ◾
        cp in 0x2B00..0x2BFF || // ⭐ ⬛
        cp == 0xFE0F || // emoji presentation selector
        cp == 0x20E3 // combining keycap

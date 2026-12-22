package com.pennywiseai.tracker.presentation.settings

import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import com.pennywiseai.tracker.ui.theme.isDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import androidx.compose.material3.toShape
import com.pennywiseai.tracker.BuildConfig
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.Constants
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.effects.TurningShape
import com.pennywiseai.tracker.ui.effects.reveal
import com.pennywiseai.tracker.ui.effects.springClick
import com.pennywiseai.tracker.ui.effects.tonal
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

data class FAQItem(
    @StringRes val question: Int,
    @StringRes val answer: Int,
    val linkLabel: String? = null,
    val linkUrl: String? = null
)

private data class GuideChapter(
    val id: String,
    @StringRes val title: Int,
    val icon: ImageVector,
    val color: Color,
    val shape: RoundedPolygon,
    val items: List<FAQItem>
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FAQScreen(
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val hazeState = remember { HazeState() }
    val cs = MaterialTheme.colorScheme

    val chapters = remember {
        listOf(
            GuideChapter(
                id = "tx_types",
                title = R.string.faq_transaction_types_section,
                icon = Icons.Default.SwapHoriz,
                color = Color(0xFFF97316),
                shape = androidx.compose.material3.MaterialShapes.Cookie9Sided,
                items = listOf(
                    FAQItem(R.string.faq_credit_meaning_question, R.string.faq_credit_meaning_answer),
                    FAQItem(R.string.faq_wallet_credit_question, R.string.faq_wallet_credit_answer),
                    FAQItem(R.string.faq_transaction_types_question, R.string.faq_transaction_types_answer),
                    FAQItem(R.string.faq_transfer_vs_expense_question, R.string.faq_transfer_vs_expense_answer),
                    FAQItem(R.string.faq_quick_edit_undo_question, R.string.faq_quick_edit_undo_answer),
                    FAQItem(R.string.faq_needs_vs_wants_question, R.string.faq_needs_vs_wants_answer),
                    FAQItem(R.string.faq_linking_refunds_question, R.string.faq_linking_refunds_answer),
                    FAQItem(R.string.faq_reimbursable_question, R.string.faq_reimbursable_answer),
                    FAQItem(R.string.faq_splits_and_exclude_question, R.string.faq_splits_and_exclude_answer)
                )
            ),
            GuideChapter(
                id = "sms_parsing",
                title = R.string.faq_sms_parsing_section,
                icon = Icons.AutoMirrored.Filled.Message,
                color = Color(0xFF0EA5E9),
                shape = androidx.compose.material3.MaterialShapes.Sunny,
                items = listOf(
                    FAQItem(R.string.faq_sms_not_detected_question, R.string.faq_sms_not_detected_answer),
                    FAQItem(R.string.faq_email_sync_how_question, R.string.faq_email_sync_how_answer),
                    FAQItem(R.string.faq_email_sync_modes_question, R.string.faq_email_sync_modes_answer),
                    FAQItem(R.string.faq_email_dedup_question, R.string.faq_email_dedup_answer),
                    FAQItem(R.string.faq_email_security_question, R.string.faq_email_security_answer),
                    FAQItem(R.string.faq_duplicates_question, R.string.faq_duplicates_answer),
                    FAQItem(
                        com.pennywiseai.tracker.utils.LocationFlavorBehavior.faqLocationQuestionRes(),
                        com.pennywiseai.tracker.utils.LocationFlavorBehavior.faqLocationAnswerRes(),
                    ),
                    FAQItem(R.string.faq_smart_rules_question, R.string.faq_smart_rules_answer)
                )
            ),
            GuideChapter(
                id = "privacy",
                title = R.string.faq_privacy_section,
                icon = Icons.Default.Security,
                color = Color(0xFF22C55E),
                shape = androidx.compose.material3.MaterialShapes.Clover4Leaf,
                items = listOf(
                    FAQItem(R.string.faq_data_secure_question, R.string.faq_data_secure_answer),
                    FAQItem(R.string.faq_backup_question, R.string.faq_backup_answer),
                    FAQItem(R.string.faq_data_access_question, R.string.faq_data_access_answer),
                    FAQItem(R.string.faq_privacy_lock_question, R.string.faq_privacy_lock_answer),
                    FAQItem(R.string.faq_anti_theft_shake_question, R.string.faq_anti_theft_shake_answer),
                    FAQItem(R.string.faq_custom_pin_question, R.string.faq_custom_pin_answer),
                    FAQItem(R.string.faq_demo_mode_question, R.string.faq_demo_mode_answer)
                )
            ),
            GuideChapter(
                id = "ai",
                title = R.string.faq_ai_section,
                icon = Icons.Default.Psychology,
                color = Color(0xFFEAB308),
                shape = androidx.compose.material3.MaterialShapes.Gem,
                items = listOf(
                    FAQItem(R.string.faq_ai_download_question, R.string.faq_ai_download_answer),
                    FAQItem(R.string.faq_ai_ask_question, R.string.faq_ai_ask_answer),
                    FAQItem(
                        R.string.faq_finbrain_overview_question,
                        R.string.faq_finbrain_overview_answer,
                        linkLabel = "Read the Financial Brain guide",
                        linkUrl = com.pennywiseai.tracker.core.Constants.Links.FINANCIAL_BRAIN_GUIDE_DOC_URL
                    ),
                    FAQItem(
                        R.string.faq_finbrain_why_wait_question,
                        R.string.faq_finbrain_why_wait_answer,
                        linkLabel = "Read the Financial Brain guide",
                        linkUrl = com.pennywiseai.tracker.core.Constants.Links.FINANCIAL_BRAIN_GUIDE_DOC_URL
                    )
                )
            ),
            GuideChapter(
                id = "accounts",
                title = R.string.faq_accounts_section,
                icon = Icons.Default.AccountBalance,
                color = Color(0xFFA855F7),
                shape = androidx.compose.material3.MaterialShapes.Flower,
                items = listOf(
                    FAQItem(R.string.faq_manual_accounts_question, R.string.faq_manual_accounts_answer),
                    FAQItem(R.string.faq_multiple_accounts_question, R.string.faq_multiple_accounts_answer),
                    FAQItem(R.string.faq_ignored_vs_tracking_question, R.string.faq_ignored_vs_tracking_answer),
                    FAQItem(R.string.faq_analytics_trends_auto_question, R.string.faq_analytics_trends_auto_answer),
                    FAQItem(
                        R.string.faq_external_automation_question,
                        R.string.faq_external_automation_answer,
                        linkLabel = "Read the Automation guide",
                        linkUrl = com.pennywiseai.tracker.core.Constants.Links.AUTOMATION_GUIDE_DOC_URL
                    )
                )
            )
        )
    }

    var query by remember { mutableStateOf("") }
    var expandedChapters by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expandedItemKey by remember { mutableStateOf<String?>(null) }

    // Filter chapters and items based on search query (matches chapter title, question, or answer)
    val filteredChapters = remember(query, chapters) {
        if (query.isBlank()) chapters
        else {
            chapters.mapNotNull { ch ->
                val titleMatches = context.getString(ch.title).contains(query, ignoreCase = true)
                if (titleMatches) {
                    ch
                } else {
                    val matchingItems = ch.items.filter { item ->
                        val q = context.getString(item.question)
                        val a = context.getString(item.answer)
                        q.contains(query, ignoreCase = true) || a.contains(query, ignoreCase = true)
                    }
                    if (matchingItems.isNotEmpty()) ch.copy(items = matchingItems) else null
                }
            }
        }
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    PennyWiseScaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        customTopBar = {
            CustomTitleTopAppBar(
                scrollBehaviorSmall = scrollBehavior,
                scrollBehaviorLarge = scrollBehavior,
                title = "",
                hasBackButton = true,
                navigationContent = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.faq_back)
                        )
                    }
                },
                hazeState = hazeState
            )
        }
    ) { paddingValues ->
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState)
                    .padding(paddingValues),
                state = listState,
                contentPadding = PaddingValues(bottom = Spacing.xxl),
                verticalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                item("faq_title") {
                    Text(
                        text = stringResource(R.string.faq_title),
                        style = MaterialTheme.typography.displaySmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Dimensions.Padding.content)
                    )
                }

                // ── Hero Banner ──
                item("hero") {
                    FieldGuideHero()
                }

                // ── Search Pill ──
                item("search") {
                    Box(modifier = Modifier.padding(horizontal = Dimensions.Padding.content)) {
                        FieldGuideSearchBar(
                            query = query,
                            onQueryChange = { query = it }
                        )
                    }
                }

                // ── Empty State ──
                if (filteredChapters.isEmpty()) {
                    item("empty") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(Spacing.xl),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                Icons.Default.SearchOff,
                                contentDescription = null,
                                modifier = Modifier.size(48.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(Spacing.sm))
                            Text(
                                text = stringResource(R.string.faq_search_empty_title, query),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(R.string.faq_search_empty_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                // ── Chapters & Questions ──
                filteredChapters.forEachIndexed { chapterIndex, chapter ->
                    val isChapterExpanded = query.isNotBlank() || chapter.id in expandedChapters
                    item("ch_header_${chapter.id}") {
                        Box(modifier = Modifier.padding(horizontal = Dimensions.Padding.content).reveal(chapterIndex)) {
                            ChapterHeaderCard(
                                chapter = chapter,
                                index = chapterIndex + 1,
                                isExpanded = isChapterExpanded,
                                onClick = {
                                    expandedChapters = if (chapter.id in expandedChapters) {
                                        expandedChapters - chapter.id
                                    } else {
                                        expandedChapters + chapter.id
                                    }
                                }
                            )
                        }
                    }

                    item("ch_items_${chapter.id}") {
                        AnimatedVisibility(
                            visible = isChapterExpanded,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut()
                        ) {
                            Column(
                                modifier = Modifier
                                    .padding(horizontal = Dimensions.Padding.content),
                                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                            ) {
                                chapter.items.forEach { item ->
                                    val key = "${chapter.id}_${item.question}"
                                    val isExpanded = expandedItemKey == key
                                    QuestionExpandableCard(
                                        item = item,
                                        isExpanded = isExpanded,
                                        color = chapter.color,
                                        onClick = {
                                            expandedItemKey = if (isExpanded) null else key
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                // ── Online Guide Button (at end of screen, spaced like chapters) ──
                item("web_guide") {
                    val context = LocalContext.current
                    val cs = MaterialTheme.colorScheme
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Dimensions.Padding.content)
                            .clip(RoundedCornerShape(18.dp))
                            .clickable {
                                context.startActivity(
                                    Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse(com.pennywiseai.tracker.core.Constants.Links.WEB_SITE_URL)
                                    )
                                )
                            },
                        shape = RoundedCornerShape(18.dp),
                        color = Color.Transparent
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Spacing.md, vertical = Spacing.smd),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.smd)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.MenuBook,
                                contentDescription = null,
                                tint = cs.primary,
                                modifier = Modifier.size(24.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.faq_web_guide_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.faq_web_guide_subtitle),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = cs.onSurfaceVariant
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                tint = cs.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Header description matching other settings pages.
 */
@Composable
private fun FieldGuideHero() {
    val cs = MaterialTheme.colorScheme
    Text(
        text = stringResource(R.string.faq_hero_subtitle),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Normal,
        color = cs.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.Padding.content)
            .padding(top = Spacing.xs, bottom = Spacing.xs)
    )
}

/**
 * Search bar with clear button.
 */
@Composable
private fun FieldGuideSearchBar(
    query: String,
    onQueryChange: (String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(CircleShape)
            .background(cs.surfaceContainerHigh)
            .padding(horizontal = Spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.Search, contentDescription = null, tint = cs.onSurfaceVariant)
        Spacer(modifier = Modifier.width(Spacing.sm))
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = cs.onSurface),
            cursorBrush = SolidColor(cs.primary),
            decorationBox = { innerTextField ->
                if (query.isEmpty()) {
                    Text(
                        text = stringResource(R.string.guide_search_hint),
                        style = MaterialTheme.typography.bodyLarge,
                        color = cs.onSurfaceVariant
                    )
                }
                innerTextField()
            }
        )
        if (query.isNotEmpty()) {
            IconButton(onClick = { onQueryChange("") }) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = stringResource(R.string.faq_clear_search),
                    tint = cs.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Chapter header card with tonal styling and category badge.
 */
@Composable
private fun ChapterHeaderCard(
    chapter: GuideChapter,
    index: Int,
    isExpanded: Boolean,
    onClick: () -> Unit
) {
    val isDark = isDarkTheme()
    val (bg, fg) = tonal(chapter.color, isDark = isDark)
    val chevronTurn by animateFloatAsState(
        targetValue = if (isExpanded) 180f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "chapter_chevron"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .springClick(shape = RoundedCornerShape(24.dp), onClick = onClick)
            .clip(RoundedCornerShape(24.dp))
            .background(bg)
            .padding(Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .background(fg.copy(alpha = if (isDark) 0.16f else 0.12f), chapter.shape.toShape()),
            contentAlignment = Alignment.Center
        ) {
            Icon(chapter.icon, contentDescription = null, tint = fg, modifier = Modifier.size(24.dp))
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.faq_chapter_label, index),
                style = MaterialTheme.typography.labelSmall,
                color = fg.copy(alpha = 0.75f),
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(chapter.title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = fg
            )
        }

        Surface(
            shape = CircleShape,
            color = if (isDark) fg else fg.copy(alpha = 0.15f),
            contentColor = if (isDark) bg else fg
        ) {
            Text(
                text = "${chapter.items.size}",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
            )
        }

        Icon(
            imageVector = Icons.Default.ExpandMore,
            contentDescription = stringResource(if (isExpanded) R.string.faq_collapse else R.string.faq_expand),
            tint = fg,
            modifier = Modifier.graphicsLayer { rotationZ = chevronTurn }
        )
    }
}

/**
 * Expandable question and answer card with rotating chevron.
 */
@Composable
private fun QuestionExpandableCard(
    item: FAQItem,
    isExpanded: Boolean,
    color: Color,
    onClick: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val turn by animateFloatAsState(
        targetValue = if (isExpanded) 180f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "chevron_turn"
    )

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = cs.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .springClick(shape = RoundedCornerShape(16.dp), onClick = onClick)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.md)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(item.question),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    modifier = Modifier.weight(1f)
                )

                Icon(
                    imageVector = Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.graphicsLayer { rotationZ = turn }
                )
            }

            AnimatedVisibility(
                visible = isExpanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(modifier = Modifier.padding(top = Spacing.sm)) {
                    HorizontalDivider(
                        color = cs.outlineVariant.copy(alpha = 0.4f),
                        modifier = Modifier.padding(bottom = Spacing.sm)
                    )
                    Text(
                        text = stringResource(item.answer),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        lineHeight = MaterialTheme.typography.bodyMedium.lineHeight
                    )
                    if (item.linkLabel != null && item.linkUrl != null) {
                        val linkContext = LocalContext.current
                        Spacer(modifier = Modifier.height(Spacing.smd))
                        Text(
                            text = item.linkLabel,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.Bold,
                                textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline
                            ),
                            color = cs.primary,
                            modifier = Modifier.clickable {
                                linkContext.startActivity(
                                    android.content.Intent(
                                        android.content.Intent.ACTION_VIEW,
                                        android.net.Uri.parse(item.linkUrl)
                                    )
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}

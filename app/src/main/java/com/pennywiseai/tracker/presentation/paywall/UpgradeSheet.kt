package com.pennywiseai.tracker.presentation.paywall

import android.content.ClipData
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.Constants
import com.pennywiseai.tracker.ui.components.mascot.Mascot
import com.pennywiseai.tracker.ui.components.mascot.MascotMood
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * PennyWise Pro sheet.
 *
 * Nothing is sold here. Pro is not purchasable inside the app at all, so the
 * sheet lists what Pro unlocks, takes a license key, and offers Restore for
 * anyone who bought through Play while that was possible. It quotes no
 * price, launches no checkout, and points nowhere to buy one — which is what
 * keeps a consumption-only app on the right side of Play's Payments policy.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpgradeSheet(
    onDismiss: () -> Unit,
    /** The free limit that opened the sheet ("The free plan allows 3 rules."), shown above the list. */
    limitReached: String? = null,
    viewModel: UpgradeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))

    // One-shot dismiss event from the ViewModel. Modeled as a Channel/Flow
    // rather than persistent state so a stale ViewModel (Hilt scopes it to
    // the Activity, surviving sheet open/close cycles) can't re-trigger
    // dismiss on the next open. Collected once per composition.
    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                UpgradeEvent.Dismiss -> {
                    sheetState.hide()
                    onDismiss()
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        contentWindowInsets = { WindowInsets.navigationBars },
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        UpgradeSheetContent(
            state = state,
            limitReached = limitReached,
            onRestore = viewModel::onRestore,
            onCelebrationComplete = viewModel::markCelebrationComplete,
            onShowLicenseDialog = viewModel::onShowLicenseDialog,
            onRemoveLicense = viewModel::onRemoveLicense,
            onHelp = {
                runCatching {
                    context.startActivity(
                        android.content.Intent(
                            android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse(Constants.Links.DISCORD_URL),
                        ),
                    )
                }
            },
        )
    }

    if (state.showLicenseDialog) {
        LicenseKeyDialog(
            isActivating = state.isActivating,
            error = state.licenseError?.asString(),
            canMove = state.licenseCanMove,
            onActivate = viewModel::onActivateLicense,
            onMoveHere = viewModel::onMoveLicenseHere,
            onDismiss = viewModel::onDismissLicenseDialog,
        )
    }
}

@Composable
private fun UpgradeSheetContent(
    state: UpgradeUiState,
    limitReached: String?,
    onRestore: () -> Unit,
    onCelebrationComplete: () -> Unit,
    onShowLicenseDialog: () -> Unit,
    onRemoveLicense: () -> Unit,
    onHelp: () -> Unit,
) {
    // Celebration takes the whole sheet — even members shouldn't see the
    // status card when a fresh purchase has just landed.
    if (state.showCelebration) {
        CelebrationContent(onContinue = onCelebrationComplete)
        return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = Spacing.lg),
    ) {
        BrandHeader(isMember = state.isAlreadyEntitled)
        Spacer(Modifier.height(Spacing.lg))
        if (state.isAlreadyEntitled) {
            MemberCard(licenseProductName = state.licenseProductName.takeIf { state.isLicensed })
            Spacer(Modifier.height(Spacing.md))
            SupportNote(R.string.upgrade_member_thanks)
            Spacer(Modifier.height(Spacing.md))
            ManageRow(
                isLicensed = state.isLicensed,
                isRemoving = state.isActivating,
                onRestore = onRestore,
                onRemoveLicense = onRemoveLicense,
            )
            // A failed Remove keeps the key; the license dialog isn't open here.
            if (!state.showLicenseDialog) state.licenseError?.let { message ->
                Text(
                    text = message.asString(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Dimensions.Padding.content),
                )
            }
        } else {
            if (limitReached != null) {
                Text(
                    text = limitReached,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Dimensions.Padding.content)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.medium)
                        .padding(Spacing.md),
                )
                Spacer(Modifier.height(Spacing.lg))
            }
            UpgradeBody(
                state = state,
                onRestore = onRestore,
                onLicenseKey = onShowLicenseDialog,
                onHelp = onHelp,
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────
// Brand header — the one Pro accent, same tertiary tile as Settings.
// ─────────────────────────────────────────────────────────────────────────

@Composable
private fun BrandHeader(isMember: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.Padding.content),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .background(MaterialTheme.colorScheme.tertiaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.size(Dimensions.Icon.medium),
            )
        }
        Spacer(Modifier.width(Spacing.md))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.upgrade_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = if (isMember) {
                    stringResource(R.string.upgrade_subtitle_member)
                } else {
                    stringResource(R.string.upgrade_subtitle_upgrade)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────
// Upgrade variant
// ─────────────────────────────────────────────────────────────────────────

@Composable
private fun UpgradeBody(
    state: UpgradeUiState,
    onRestore: () -> Unit,
    onLicenseKey: () -> Unit,
    onHelp: () -> Unit,
) {
    IncludesBlock()
    Spacer(Modifier.height(Spacing.lg))

    SupportNote()
    Spacer(Modifier.height(Spacing.lg))

    // The only call to action left. Pro is not sold through this app, so the
    // sheet shows what Pro does and takes a key — it never quotes a price.
    Button(
        onClick = onLicenseKey,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.Padding.content)
            .height(Dimensions.Component.buttonHeight),
        shape = RoundedCornerShape(Dimensions.CornerRadius.large),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
    ) {
        Text(
            text = stringResource(R.string.upgrade_enter_license_key),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
    Spacer(Modifier.height(Spacing.md))

    // Plain text, deliberately: no hyperlink, no button that navigates, no
    // webview. Play's Payments policy FAQ allows a consumption-only app (one
    // that sells nothing in-app, which is what this sheet now is) to name
    // where its products are sold "without direct links" — its own example
    // being "Go to our website to upgrade your subscription to Premium".
    // Copy puts that same text on the clipboard; the user opens their own
    // browser. Nothing here navigates anywhere, which is what the rule bans.
    ProAvailableLine()
    Spacer(Modifier.height(Spacing.md))

    TrustRow(
        isRestoring = state.isPurchasing,
        onRestore = onRestore,
        onHelp = onHelp,
    )

    // Restore is the only thing here that can fail, and it fails silently
    // otherwise: the error used to ride along with the purchase CTA.
    state.errorMessage?.let { message ->
        Spacer(Modifier.height(Spacing.sm))
        Text(
            text = message.asString(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimensions.Padding.content),
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────
// Support note — the emotional beat at the buy moment. Reminds the buyer
// there's a real person behind the app and what their money actually funds.
// ─────────────────────────────────────────────────────────────────────────

@Composable
private fun SupportNote(@androidx.annotation.StringRes text: Int = R.string.upgrade_support_note) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.Padding.content)
            .clip(RoundedCornerShape(Dimensions.CornerRadius.large))
            .background(MaterialTheme.colorScheme.tertiaryContainer)
            .padding(Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Icon(
            imageVector = Icons.Outlined.FavoriteBorder,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.size(Dimensions.Icon.medium),
        )
        Text(
            text = stringResource(text),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
        )
    }
}

@Composable
private fun EyebrowChip(text: String, isAccent: Boolean) {
    val container = if (isAccent) {
        MaterialTheme.colorScheme.tertiaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val content = if (isAccent) {
        MaterialTheme.colorScheme.onTertiaryContainer
    } else {
        MaterialTheme.colorScheme.primary
    }
    Surface(
        color = container,
        shape = RoundedCornerShape(50),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(
                letterSpacing = 1.6.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = content,
            modifier = Modifier.padding(horizontal = Spacing.md, vertical = 6.dp),
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────
// Where Pro is sold — text plus a clipboard copy. Never a link.
// ─────────────────────────────────────────────────────────────────────────

@Composable
private fun ProAvailableLine() {
    val address = remember { Constants.Links.PRO_PAGE_URL.removePrefix("https://") }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(COPIED_LABEL_MS)
            copied = false
        }
    }

    // A column, not a row: the sentence plus the action don't share a line at
    // larger font sizes, and a stranded button reads as a layout bug.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.Padding.content),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SelectionContainer {
            Text(
                text = stringResource(R.string.upgrade_available_at, address),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        TextButton(
            onClick = {
                // Exactly the text shown above — the user pastes it themselves.
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Pro page", address))) }
                copied = true
            },
            contentPadding = PaddingValues(horizontal = Spacing.xs, vertical = Spacing.none),
            shapes = ButtonDefaults.shapes(),
        ) {
            Text(
                text = stringResource(if (copied) R.string.upgrade_copied else R.string.upgrade_copy_address),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

private const val COPIED_LABEL_MS = 2_000L

// ─────────────────────────────────────────────────────────────────────────
// Includes — checklist of unlocked features. Reassures post-decision.
// ─────────────────────────────────────────────────────────────────────────

private val PRO_FEATURES = listOf(
    R.string.upgrade_feature_rules,
    R.string.upgrade_feature_statements,
    R.string.upgrade_feature_csv,
    R.string.upgrade_feature_pdf_reports,
    R.string.upgrade_feature_merge_accounts,
    R.string.upgrade_feature_goals,
    R.string.upgrade_feature_profiles,
    R.string.upgrade_feature_trips,
    R.string.upgrade_feature_recurring,
    R.string.upgrade_feature_analytics_groups,
    R.string.upgrade_feature_folder_backup,
    R.string.upgrade_feature_ai_access,
    R.string.upgrade_feature_webhooks,
)

@Composable
private fun IncludesBlock() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.Padding.content),
    ) {
        Text(
            text = stringResource(R.string.upgrade_includes),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(vertical = Spacing.xs),
        )
        Spacer(Modifier.height(Spacing.xs))
        PRO_FEATURES.forEach { feature ->
            Row(
                modifier = Modifier.padding(vertical = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(Dimensions.Icon.small),
                )
                Spacer(Modifier.width(Spacing.sm))
                Text(
                    text = stringResource(feature),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────
// Trust row + fallback disclosure
// ─────────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrustRow(
    isRestoring: Boolean,
    onRestore: () -> Unit,
    onHelp: () -> Unit,
) {
    // FlowRow, not Row: at large accessibility font sizes these three items
    // don't fit one line on a narrow screen, and Restore must stay reachable.
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.Padding.content),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.Center,
    ) {
        TextButton(
            onClick = onRestore,
            enabled = !isRestoring,
            contentPadding = PaddingValues(horizontal = Spacing.xs, vertical = Spacing.none),
            shapes = ButtonDefaults.shapes(),
        ) {
            Text(
                text = stringResource(if (isRestoring) R.string.upgrade_restoring else R.string.upgrade_restore),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
            )
        }
        TextButton(
            onClick = onHelp,
            contentPadding = PaddingValues(horizontal = Spacing.xs, vertical = Spacing.none),
            shapes = ButtonDefaults.shapes(),
        ) {
            Text(
                text = stringResource(R.string.upgrade_get_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────
// Celebration — post-purchase moment. Animated sparkle, congratulations,
// includes list, Continue. Auto-dismisses after a short hold.
// ─────────────────────────────────────────────────────────────────────────

@Composable
private fun CelebrationContent(onContinue: () -> Unit) {
    // Auto-dismiss timer — gives the user time to read but doesn't trap
    // them. Tapping Continue short-circuits.
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(4_000L)
        onContinue()
    }

    // Run the entrance animation once on mount.
    // Copy fades in a beat after the icon pops, so the two read as a sequence.
    var animateIn by remember { mutableStateOf(false) }
    var showContent by remember { mutableStateOf(false) }
    val animationsEnabled = com.pennywiseai.tracker.ui.animations.rememberAnimationsEnabled()
    LaunchedEffect(Unit) {
        animateIn = true
        // The stagger is choreography, not a spec: skip it with animations off.
        if (animationsEnabled) kotlinx.coroutines.delay(200L)
        showContent = true
    }

    val iconScale by animateFloatAsState(
        targetValue = if (animateIn) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "celebration-icon-scale",
    )
    val contentAlpha by animateFloatAsState(
        targetValue = if (showContent) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.slowEffectsSpec(),
        label = "celebration-content-alpha",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(
                horizontal = Dimensions.Padding.content,
                vertical = Spacing.xl,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Same tertiary tile as the brand header, with the owl in it: the app's face says thanks.
        Box(
            modifier = Modifier
                .size(96.dp)
                .graphicsLayer {
                    scaleX = iconScale
                    scaleY = iconScale
                }
                .background(MaterialTheme.colorScheme.tertiaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Mascot(
                size = 64.dp,
                mood = MascotMood.Happy,
                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                alive = true,
            )
        }
        Spacer(Modifier.height(Spacing.lg))

        Column(
            modifier = Modifier.graphicsLayer { alpha = contentAlpha },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            EyebrowChip(text = stringResource(R.string.upgrade_welcome_eyebrow), isAccent = true)
            Spacer(Modifier.height(Spacing.md))
            Text(
                text = stringResource(R.string.upgrade_celebration_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(Spacing.xs))
            Text(
                text = stringResource(R.string.upgrade_celebration_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(Spacing.lg))

            // Quiet recap of what they unlocked.
            Column(
                modifier = Modifier.fillMaxWidth(),
            ) {
                PRO_FEATURES.forEach { feature ->
                    Row(
                        modifier = Modifier.padding(vertical = Spacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(Dimensions.Icon.small),
                        )
                        Spacer(Modifier.width(Spacing.sm))
                        Text(
                            text = stringResource(feature),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            Spacer(Modifier.height(Spacing.lg))

            Button(
                onClick = onContinue,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Text(
                    text = stringResource(R.string.upgrade_continue),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────
// Member variant — already entitled. Status block + manage row.
// ─────────────────────────────────────────────────────────────────────────

@Composable
private fun MemberCard(licenseProductName: String?) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.Padding.content),
    ) {
        Column(
            modifier = Modifier.padding(
                horizontal = Dimensions.Padding.card,
                vertical = Spacing.lg,
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            EyebrowChip(text = stringResource(R.string.upgrade_active_eyebrow), isAccent = true)
            Spacer(Modifier.height(Spacing.md))
            Text(
                text = stringResource(R.string.upgrade_active_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            if (licenseProductName != null) {
                Spacer(Modifier.height(Spacing.xs))
                Text(
                    text = stringResource(R.string.upgrade_via_license_key, licenseProductName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(Spacing.md))
            IncludesBlock()
        }
    }
}

@Composable
private fun ManageRow(
    isLicensed: Boolean,
    isRemoving: Boolean,
    onRestore: () -> Unit,
    onRemoveLicense: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(stringResource(R.string.upgrade_remove_license_title)) },
            text = { Text(stringResource(R.string.upgrade_remove_license_message)) },
            confirmButton = {
                TextButton(
                    onClick = { confirmRemove = false; onRemoveLicense() },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(R.string.upgrade_remove_license_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.upgrade_remove_license_keep))
                }
            },
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.Padding.content),
        horizontalArrangement = Arrangement.Center,
    ) {
        if (isLicensed) {
            // Frees the one allowed activation so the key can be used on
            // another phone. Play subscribers get the Play manage link instead.
            TextButton(onClick = { confirmRemove = true }, enabled = !isRemoving, shapes = ButtonDefaults.shapes()) {
                Text(
                    text = stringResource(R.string.upgrade_remove_license_key),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                )
            }
        } else TextButton(
            onClick = {
                runCatching {
                    val intent = android.content.Intent(
                        android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse(
                            "https://play.google.com/store/account/subscriptions" +
                                "?package=${context.packageName}",
                        ),
                    )
                    context.startActivity(intent)
                }
            },
            shapes = ButtonDefaults.shapes(),
        ) {
            Text(
                text = stringResource(R.string.upgrade_manage_subscription),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
            )
        }
        TextButton(onClick = onRestore, shapes = ButtonDefaults.shapes()) {
            Text(
                text = stringResource(R.string.upgrade_restore),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

package com.pennywiseai.tracker.presentation.finbrain

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.domain.finbrain.CityTier
import com.pennywiseai.tracker.domain.finbrain.EligibilityBottleneck
import com.pennywiseai.tracker.domain.finbrain.EligibilityStatus
import com.pennywiseai.tracker.domain.finbrain.ExpenseBucket
import com.pennywiseai.tracker.domain.finbrain.FinBrainSnapshot
import com.pennywiseai.tracker.domain.finbrain.HealthSeverity
import com.pennywiseai.tracker.domain.finbrain.PurchaseKind
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.theme.expense
import com.pennywiseai.tracker.ui.theme.income
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.FOREGROUND_LOCATION_PERMISSIONS
import com.pennywiseai.tracker.utils.LocationPermissionRationaleDialog
import com.pennywiseai.tracker.utils.findFragmentActivity
import com.pennywiseai.tracker.utils.hasForegroundLocationPermission
import com.pennywiseai.tracker.utils.shouldShowForegroundLocationRationale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FinancialBrainEligibilityScreen(
    onNavigateBack: () -> Unit,
    onNavigateToConfig: (() -> Unit)?,
    viewModel: FinancialBrainEligibilityViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snapshot = uiState.snapshot
    val currency = snapshot?.currencyCode ?: "INR"

    var showSetupDobPicker by rememberSaveable { mutableStateOf(false) }
    var showLocationPermissionRationaleDialog by rememberSaveable { mutableStateOf(false) }
    var purchaseAmountFocused by remember { mutableStateOf(false) }
    var targetMonthsFocused by remember { mutableStateOf(false) }
    var showPlanSinkingDialog by rememberSaveable { mutableStateOf(false) }
    var dismissedNoTransactionsDialog by rememberSaveable { mutableStateOf(false) }

    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val isImeVisible = WindowInsets.isImeVisible

    LaunchedEffect(uiState.transientMessage) {
        val msg = uiState.transientMessage
        if (!msg.isNullOrBlank()) {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            viewModel.clearTransientMessage()
        }
    }

    if (!uiState.isLoading && !uiState.isDemoMode && !uiState.hasTransactions && !dismissedNoTransactionsDialog) {
        AlertDialog(
            onDismissRequest = { dismissedNoTransactionsDialog = true },
            title = { Text(stringResource(R.string.fin_brain_no_txns_title)) },
            text = { Text(stringResource(R.string.fin_brain_no_txns_body)) },
            confirmButton = {
                TextButton(onClick = { dismissedNoTransactionsDialog = true }) {
                    Text(stringResource(R.string.fin_brain_no_txns_action))
                }
            }
        )
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        if (hasForegroundLocationPermission(context)) {
            viewModel.onDetectSetupCity()
        } else {
            showLocationPermissionRationaleDialog = true
        }
    }

    val hasTuningBanner = uiState.tuningBannerText != null && onNavigateToConfig != null
    val hasCashSanityNudge = uiState.cashSanityNudgeText != null && onNavigateToConfig != null
    val purchaseCheckItemIndex = remember(
        uiState.isDemoMode,
        snapshot?.debtRecovery,
        hasCashSanityNudge,
        hasTuningBanner
    ) {
        (if (uiState.isDemoMode) 1 else 0) +
            1 + // HealthOverviewCard
            (if (snapshot?.debtRecovery != null) 1 else 0) +
            (if (hasCashSanityNudge) 1 else 0) +
            (if (hasTuningBanner) 1 else 0)
    }
    val compromisesItemIndex = purchaseCheckItemIndex + 1
    val currentEval = uiState.whatIfResult?.adjustedEligibility ?: uiState.eligibilityResult
    val hasCompromisesCard = currentEval != null && uiState.purchaseKind == PurchaseKind.WANT_GENERAL

    LaunchedEffect(purchaseAmountFocused, targetMonthsFocused, isImeVisible, hasCompromisesCard) {
        if (isImeVisible &&
            snapshot != null &&
            !uiState.requiresQuickSetup &&
            !uiState.isBrainDisabledButComplete
        ) {
            when {
                targetMonthsFocused && hasCompromisesCard -> {
                    delay(150)
                    listState.animateScrollToItem(compromisesItemIndex)
                }
                purchaseAmountFocused -> {
                    delay(150)
                    listState.animateScrollToItem(purchaseCheckItemIndex)
                }
            }
        }
    }

    PennyWiseScaffold(
        title = stringResource(R.string.settings_financial_brain_title),
        navigationIcon = {
            IconButton(onClick = onNavigateBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.fin_brain_back)
                )
            }
        },
        actions = {
            IconButton(
                onClick = {
                    context.startActivity(
                        Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse(com.pennywiseai.tracker.core.Constants.Links.FINANCIAL_BRAIN_GUIDE_DOC_URL)
                        )
                    )
                }
            ) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = "How Financial Brain math works"
                )
            }
            if (onNavigateToConfig != null) {
                IconButton(onClick = onNavigateToConfig) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = stringResource(R.string.fin_brain_settings)
                    )
                }
            }
        }
    ) { paddingValues ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .consumeWindowInsets(paddingValues)
                .imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (uiState.isDemoMode) {
                item(key = "demo_banner") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                "Demo Mode · Financial Brain Preview",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            Text(
                                "Exploring with simulated 12-month tagged ledger & pre-filled profile. Exit Demo in Home to use your real finances.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.85f)
                            )
                        }
                    }
                }
            }

            if (uiState.requiresQuickSetup) {
                item(key = "quick_setup") {
                    QuickSetupCard(
                        draft = uiState.quickSetup,
                        currency = currency,
                        trackedLiquidCash = uiState.trackedLiquidCash,
                        onOpenDatePicker = { showSetupDobPicker = true },
                        onCityQueryChange = viewModel::onSetupCityQueryChanged,
                        onSelectCity = viewModel::onSelectSetupCity,
                        onSelectManualTier = viewModel::onSelectSetupManualTier,
                        onDetectCity = {
                            if (hasForegroundLocationPermission(context)) {
                                viewModel.onDetectSetupCity()
                            } else if (shouldShowForegroundLocationRationale(context.findFragmentActivity())) {
                                showLocationPermissionRationaleDialog = true
                            } else {
                                locationPermissionLauncher.launch(FOREGROUND_LOCATION_PERMISSIONS)
                            }
                        },
                        onLiquidCashChange = viewModel::onSetupLiquidCashChanged,
                        onUseTrackedCash = viewModel::onUseAppLiquidCashForSetup,
                        onActivate = viewModel::completeQuickSetup
                    )
                }
            } else if (uiState.isBrainDisabledButComplete) {
                item(key = "disabled_banner") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Financial Brain is Turned Off", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Turn Financial Brain back on to run your Wants Wallet simulation and purchase checks.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(onClick = viewModel::enableBrain, modifier = Modifier.fillMaxWidth()) {
                                Text("Turn On Financial Brain")
                            }
                        }
                    }
                }
            } else if (snapshot != null) {
                // 1. Health & Wants Allowance Header
                item(key = "health_overview") {
                    HealthOverviewCard(
                        snapshot = snapshot,
                        currency = currency,
                        onNavigateToConfig = onNavigateToConfig
                    )
                }

                // 2. Wants Debt Recovery Coach (shown automatically when in Wants Debt)
                snapshot.debtRecovery?.let { debtPlan ->
                    item(key = "debt_recovery") {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                    Text("Wants Debt Recovery Coach", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                }
                                Text(
                                    "Current Wants Wallet Debt: ${fmt(debtPlan.debtAmount, currency)}" +
                                        (debtPlan.deepestDebtMonth?.let { " (Peak ${fmt(debtPlan.deepestDebtAmount, currency)} in $it)" }.orEmpty()),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                val clearEta = debtPlan.projectedClearMonth50?.let { "$it (${debtPlan.monthsAtNormal50} mo)" }
                                    ?: "Blocked at current pace"
                                Text("• Estimated time to clear: $clearEta", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "• To clear in ${debtPlan.defaultPaydownMonths} mo, limit monthly Wants to ${fmt(debtPlan.recommendedMonthlyWantsCap, currency)}/mo.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                if (debtPlan.topDrivers.isNotEmpty()) {
                                    HorizontalDivider()
                                    Text("Top Want Drivers", style = MaterialTheme.typography.labelLarge)
                                    debtPlan.topDrivers.take(3).forEach { driver ->
                                        Text(
                                            "  • ${driver.merchantName} (${driver.category}, ${driver.date}): ${fmt(driver.amount, currency)}",
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 2b. Freshness / Sanity Nudge when Liquid Cash looks stale or skewed (Option 4)
                val cashNudge = uiState.cashSanityNudgeText
                if (cashNudge != null && onNavigateToConfig != null) {
                    item(key = "cash_sanity_nudge") {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.75f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onNavigateToConfig() }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = cashNudge,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = viewModel::dismissCashSanityNudge,
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Dismiss",
                                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // 2c. Dismissible "Finish Tuning Your Brain" Banner (Option 1)
                val tuningText = uiState.tuningBannerText
                if (tuningText != null && onNavigateToConfig != null) {
                    item(key = "tuning_banner") {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onNavigateToConfig() }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Settings,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Finish Tuning Your Brain",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = tuningText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(
                                    onClick = viewModel::dismissTuningBanner,
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Dismiss",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                val whatIf = uiState.whatIfResult
                val eval = currentEval

                // 3. New Item Purchase Check Calculator
                item(key = "purchase_check") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("New Item Purchase Check", style = MaterialTheme.typography.titleMedium)
                            OutlinedTextField(
                                value = uiState.purchaseAmountInput,
                                onValueChange = viewModel::onPurchaseAmountChanged,
                                label = { Text("Enter item cost ($currency)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onFocusChanged { purchaseAmountFocused = it.isFocused }
                            )

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "For:",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier
                                        .align(Alignment.CenterVertically)
                                        .padding(end = 2.dp)
                                )
                                listOf(
                                    PurchaseKind.HOME to "Home",
                                    PurchaseKind.VEHICLE to "Vehicle",
                                    PurchaseKind.ESSENTIAL_NEED to "Essential item",
                                    PurchaseKind.WANT_GENERAL to "Something else"
                                ).forEach { (kind, label) ->
                                    FilterChip(
                                        selected = uiState.purchaseKind == kind,
                                        onClick = { viewModel.onPurchaseKindSelected(kind) },
                                        label = {
                                            Text(
                                                text = label,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    )
                                }
                            }

                            if (eval != null) {
                                val useBoost = uiState.whatIfUseAccelerated70
                                val activeWait = if (useBoost) eval.finalWaitMonthsStretched else eval.finalWaitMonthsNormal
                                val activeUnlock = if (useBoost) eval.unlockMonthStretched else eval.unlockMonthNormal
                                val gateAWait = if (useBoost) eval.gateA.waitMonthsStretched else eval.gateA.waitMonthsNormal
                                val gateBWait = if (useBoost) eval.gateB.waitMonthsStretched else eval.gateB.waitMonthsNormal
                                val advice = eval.specializedAdvice

                                val (statusText, badgeColor, badgeContentColor) = when {
                                    eval.status == EligibilityStatus.ELIGIBLE_NOW -> Triple(
                                        advice?.headline ?: "ELIGIBLE NOW",
                                        MaterialTheme.colorScheme.primaryContainer,
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                    advice != null && eval.status == EligibilityStatus.WAIT -> Triple(
                                        advice.headline,
                                        MaterialTheme.colorScheme.secondaryContainer,
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                    advice != null -> Triple(
                                        advice.headline,
                                        MaterialTheme.colorScheme.errorContainer,
                                        MaterialTheme.colorScheme.onErrorContainer
                                    )
                                    activeWait != null -> Triple(
                                        "WAIT $activeWait MONTHS (${activeUnlock ?: "--"})",
                                        MaterialTheme.colorScheme.secondaryContainer,
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                    else -> Triple(
                                        "BLOCKED — ADJUST HABITS",
                                        MaterialTheme.colorScheme.errorContainer,
                                        MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                                Surface(
                                    color = badgeColor,
                                    contentColor = badgeContentColor,
                                    shape = MaterialTheme.shapes.medium,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(statusText, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                        val reasonDesc = advice?.summary ?: when (eval.bottleneck) {
                                            EligibilityBottleneck.NONE -> "Both Wants Wallet and 7-month Cash Runway stay intact."
                                            EligibilityBottleneck.WANTS_WALLET -> "Wants Wallet needs more monthly accumulation."
                                            EligibilityBottleneck.CASH_RUNWAY -> "Emergency Cash Runway protects your 7-month safety fund."
                                            EligibilityBottleneck.BOTH -> "Both Wants Wallet and Emergency Cash Runway require buildup."
                                            EligibilityBottleneck.BLOCKED_NO_SURPLUS -> "Monthly Needs + Wants leave zero surplus."
                                        }
                                        Text(reasonDesc, style = MaterialTheme.typography.bodyMedium)
                                        if (eval.workDaysCost != null && eval.purchaseKind != PurchaseKind.HOME) {
                                            val days = eval.workDaysCost.roundToInt().coerceAtLeast(1)
                                            Text(
                                                "Equals ~$days day${if (days == 1) "" else "s"} of your monthly take-home pay.",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = badgeContentColor.copy(alpha = 0.85f)
                                            )
                                        }
                                        if (eval.exceedsWalletCap && eval.purchaseKind == PurchaseKind.WANT_GENERAL) {
                                            Text(
                                                "Note: Purchase exceeds 30-month Wants Wallet limit (${fmt(eval.currentWalletCap, currency)}).",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                color = badgeContentColor.copy(alpha = 0.88f)
                                            )
                                        }
                                    }
                                }

                                if (advice != null && advice.checks.isNotEmpty()) {
                                    val goodColor = MaterialTheme.colorScheme.income
                                    val badColor = MaterialTheme.colorScheme.expense
                                    Surface(
                                        tonalElevation = 1.dp,
                                        shape = MaterialTheme.shapes.small,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            advice.checks.forEach { line ->
                                                Text(
                                                    text = buildAnnotatedString {
                                                        withStyle(
                                                            SpanStyle(
                                                                color = if (line.passed) goodColor else badColor,
                                                                fontWeight = FontWeight.Bold
                                                            )
                                                        ) {
                                                            append(if (line.passed) "✓ " else "⚠ ")
                                                        }
                                                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                                                            append("${line.label}: ")
                                                        }
                                                        append(line.detail)
                                                    },
                                                    style = MaterialTheme.typography.bodyMedium
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Surface(
                                            tonalElevation = 1.dp,
                                            shape = MaterialTheme.shapes.small,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text("Wants Wallet", style = MaterialTheme.typography.labelLarge)
                                                Text("Shortfall: ${fmt(eval.gateA.shortfall, currency)}", style = MaterialTheme.typography.bodyMedium)
                                                Text("Wait: ${gateAWait?.let { "$it mo" } ?: "Blocked"}", style = MaterialTheme.typography.bodyMedium)
                                            }
                                        }
                                        Surface(
                                            tonalElevation = 1.dp,
                                            shape = MaterialTheme.shapes.small,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text("Cash Runway", style = MaterialTheme.typography.labelLarge)
                                                Text("Shortfall: ${fmt(eval.gateB.shortfall, currency)}", style = MaterialTheme.typography.bodyMedium)
                                                Text("Wait: ${gateBWait?.let { "$it mo" } ?: "Blocked"}", style = MaterialTheme.typography.bodyMedium)
                                            }
                                        }
                                    }
                                }

                                eval.minimumMonthlyWantsCutToUnblock?.let { minCut ->
                                    Text(
                                        "Minimum monthly Wants cut to start saving: ${fmt(minCut, currency)}/mo",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }

                                if (eval.status != EligibilityStatus.ELIGIBLE_NOW && eval.purchaseKind != PurchaseKind.HOME) {
                                    val suggestedMonths = (activeWait ?: 12).coerceIn(3, 60)
                                    val monthlyReserve = eval.purchaseAmount / suggestedMonths.toDouble()
                                    OutlinedButton(
                                        onClick = { showPlanSinkingDialog = true },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("+ Plan as Sinking Fund (${fmt(monthlyReserve, currency)}/mo)")
                                    }
                                }
                            }
                        }
                    }
                }

                // 4. Compromises you can make (for discretionary Wants)
                if (hasCompromisesCard) {
                    item(key = "compromises_card") {
                        val useBoost = uiState.whatIfUseAccelerated70
                        val activeWait = if (useBoost) eval.finalWaitMonthsStretched else eval.finalWaitMonthsNormal
                        val baseEval = uiState.eligibilityResult
                        val monthsSaved = whatIf?.monthsSavedVsNormal ?: 0
                        val unblockedFromInfinite = baseEval?.status == EligibilityStatus.BLOCKED && eval.status != EligibilityStatus.BLOCKED
                        val unlockedNow = baseEval != null &&
                            baseEval.status != EligibilityStatus.ELIGIBLE_NOW &&
                            eval.status == EligibilityStatus.ELIGIBLE_NOW
                        val waitImproved = unlockedNow || unblockedFromInfinite || monthsSaved > 0
                        val maxSlider = snapshot.baseline.avgWants.coerceAtLeast(1000.0).toFloat()
                        val currentSlider = (uiState.whatIfWantsCutInput.toFloatOrNull() ?: 0f).coerceIn(0f, maxSlider)
                        val sliderReducedWait = currentSlider > 0f && waitImproved
                        val goodColor = MaterialTheme.colorScheme.income

                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("Compromises you can make", style = MaterialTheme.typography.titleMedium)

                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = if (waitImproved) {
                                        goodColor.copy(alpha = 0.14f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 40.dp)
                                        .clickable(enabled = waitImproved) {
                                            coroutineScope.launch {
                                                listState.animateScrollToItem(purchaseCheckItemIndex)
                                            }
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        val statusSummary = when {
                                            unlockedNow -> "Verdict updated above: ELIGIBLE NOW · Tap to check ↑"
                                            monthsSaved > 0 && activeWait != null ->
                                                "Verdict updated above: WAIT $activeWait mo (−$monthsSaved mo) · Tap to check ↑"
                                            unblockedFromInfinite && activeWait != null ->
                                                "Verdict updated above: WAIT $activeWait mo (unblocked) · Tap to check ↑"
                                            eval.status == EligibilityStatus.ELIGIBLE_NOW ->
                                                "Already eligible above without extra compromises"
                                            else ->
                                                "Verdict above: ${activeWait?.let { "WAIT $it mo" } ?: "BLOCKED"} (adjust below to test)"
                                        }
                                        Text(
                                            text = statusSummary,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (waitImproved) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (waitImproved) goodColor else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                        Text(
                                            "I'm ready to decrease my Savings for this Want",
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                        val shiftNote = if (uiState.whatIfUseAccelerated70 && whatIf != null) {
                                            "Shifted ${fmt(whatIf.monthlyInvestmentTradeOff, currency)}/mo from Extra Investments to Wants"
                                        } else {
                                            "Off — Extra Investments stay untouched"
                                        }
                                        Text(
                                            shiftNote,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = if (uiState.whatIfUseAccelerated70) goodColor else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Switch(
                                        checked = uiState.whatIfUseAccelerated70,
                                        onCheckedChange = viewModel::onWhatIfAcceleratedChanged
                                    )
                                }

                                Text(
                                    "I can cut down on my wants by: ${fmt(currentSlider.toDouble(), currency)}/mo",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (sliderReducedWait) goodColor else MaterialTheme.colorScheme.onSurface
                                )
                                val sliderState = remember(maxSlider) {
                                    SliderState(
                                        value = currentSlider,
                                        trackRange = 0f..maxSlider
                                    )
                                }
                                sliderState.value = currentSlider
                                Slider(
                                    state = sliderState,
                                    onValueChange = { viewModel.onWhatIfWantsCutSlider(it.toDouble()) },
                                    colors = if (sliderReducedWait) {
                                        SliderDefaults.colors(
                                            thumbColor = goodColor,
                                            activeTrackColor = goodColor
                                        )
                                    } else {
                                        SliderDefaults.colors()
                                    }
                                )

                                OutlinedTextField(
                                    value = uiState.whatIfTargetMonthsInput,
                                    onValueChange = viewModel::onWhatIfTargetMonthsChanged,
                                    label = { Text("Goal unlock timeline (months, e.g. 6)") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .onFocusChanged { targetMonthsFocused = it.isFocused }
                                )

                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 56.dp)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        val reqCut = whatIf?.requiredCutForTargetMonths
                                        val extraCash = whatIf?.extraCashNeededForTargetMonths
                                        val minEffectiveMonths = whatIf?.minEffectiveTargetMonths
                                        val minMonthsReason = whatIf?.minTargetMonthsEffectReason
                                        val parsedTargetMonths = uiState.whatIfTargetMonthsInput.toIntOrNull()
                                        val thresholdHint = minMonthsReason?.let { reason ->
                                            if (minEffectiveMonths != null && minEffectiveMonths > 1) {
                                                "Keeping this below $minEffectiveMonths months has no effect on the Wants cut, because $reason."
                                            } else {
                                                "Changing target months has no effect on the Wants cut, because $reason."
                                            }
                                        }
                                        if (uiState.whatIfTargetMonthsInput.isBlank() || reqCut == null) {
                                            Text(
                                                "Enter target months to find the required monthly Wants cut without changing your top verdict yet.",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            thresholdHint?.let { hint ->
                                                Text(
                                                    hint,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        } else if (reqCut <= 0.0) {
                                            Text(
                                                "Already unlocks within ${uiState.whatIfTargetMonthsInput} mo without extra cuts.",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = goodColor
                                            )
                                        } else {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    "• Need Wants cut of ${fmt(reqCut, currency)}/mo",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                if (reqCut <= maxSlider.toDouble()) {
                                                    TextButton(
                                                        onClick = { viewModel.onWhatIfWantsCutSlider(reqCut) },
                                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                                    ) {
                                                        Text("Apply to slider")
                                                    }
                                                }
                                            }
                                            extraCash?.let { lump ->
                                                Text(
                                                    "• Plus ${fmt(lump, currency)} cash today to meet Cash Runway by month ${uiState.whatIfTargetMonthsInput}",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            if (thresholdHint != null && (minEffectiveMonths == null || (parsedTargetMonths != null && parsedTargetMonths < minEffectiveMonths))) {
                                                Text(
                                                    thresholdHint,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 5. 24-Month Habit & Idle Cash Card
                item(key = "habit_check") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("24-Month Habit Check", style = MaterialTheme.typography.titleMedium)
                            val b = snapshot.baseline
                            val avgInc = b.avgIncome
                            val actualNeedsPct = if (avgInc > 0.0) (b.avgNeeds / avgInc) * 100.0 else 0.0
                            val actualWantsPct = if (avgInc > 0.0) (b.avgWants / avgInc) * 100.0 else 0.0
                            val actualInvPct = if (avgInc > 0.0) (b.avgInvestments / avgInc) * 100.0 else 0.0

                            val targetNeedsPct = snapshot.activeRatios.needsRatio * 100.0
                            val targetWantsPct = snapshot.activeRatios.wantsRatio * 100.0
                            val targetInvPct = snapshot.activeRatios.investmentsRatio * 100.0

                            val goodColor = MaterialTheme.colorScheme.income
                            val badColor = MaterialTheme.colorScheme.expense

                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "Avg Monthly Net Income: ${fmt(b.avgIncome, currency)}/mo",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                HabitMetricLine(
                                    label = "Needs",
                                    amount = b.avgNeeds,
                                    currency = currency,
                                    actualPct = actualNeedsPct,
                                    targetPct = targetNeedsPct,
                                    higherIsGood = false,
                                    hasBaseline = avgInc > 0.0,
                                    goodColor = goodColor,
                                    badColor = badColor
                                )
                                HabitMetricLine(
                                    label = "Wants",
                                    amount = b.avgWants,
                                    currency = currency,
                                    actualPct = actualWantsPct,
                                    targetPct = targetWantsPct,
                                    higherIsGood = false,
                                    hasBaseline = avgInc > 0.0,
                                    goodColor = goodColor,
                                    badColor = badColor
                                )
                                HabitMetricLine(
                                    label = "Investments",
                                    amount = b.avgInvestments,
                                    currency = currency,
                                    actualPct = actualInvPct,
                                    targetPct = targetInvPct,
                                    higherIsGood = true,
                                    hasBaseline = avgInc > 0.0,
                                    goodColor = goodColor,
                                    badColor = badColor
                                )
                            }

                            if (b.smoothedOneTimeNeedsSpikes + b.smoothedOneTimeWantsSpikes > 1.0) {
                                Text(
                                    "Routine pace filters out isolated one-time spikes so big yearly purchases don't skew your monthly average.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Spacer(Modifier.height(6.dp))
                            HorizontalDivider()
                            Spacer(Modifier.height(6.dp))

                            val idle = snapshot.idleCash
                            Text(
                                "Idle Cash Check: ${fmt(idle.idleCash, currency)} available to invest (Reserved ${fmt(idle.reservedCash, currency)} for 7-mo Runway, upcoming bills & Wants Wallet).",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }

                // 6. Wealth & Retirement Compass (100-Age & 25x-30x FIRE + Step-Up SIP)
                snapshot.wealthCompass?.takeIf { it.annualExpenses > 0.0 }?.let { compass ->
                    item(key = "wealth_compass") {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Wealth & Retirement Compass", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "${compass.equityPct}% Equity / ${compass.debtPct}% Safe Debt · Long-term Freedom Target",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                Spacer(Modifier.height(6.dp))
                                HorizontalDivider()
                                Spacer(Modifier.height(6.dp))

                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        "• Portfolio Split (100 − Age ${compass.ageUsed}): Keep ~${compass.equityPct}% in equity growth and ${compass.debtPct}% in safer debt/gold.",
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text(
                                        "• Financial Freedom Corpus (25×–30× annual spend of ${fmt(compass.annualExpenses, currency)}): ${fmt(compass.fireTarget25x, currency)} – ${fmt(compass.fireTarget30x, currency)}.",
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    if (compass.currentMonthlyInvest > 0.0 && compass.stepUp10SipYearsTo25x != null) {
                                        val flatText = compass.flatSipYearsTo25x?.let { "~$it yrs" } ?: "60+ yrs"
                                        Text(
                                            "• At ${fmt(compass.currentMonthlyInvest, currency)}/mo: reaches 25× target in $flatText steady, or ~${compass.stepUp10SipYearsTo25x} yrs with a 10% annual investment step-up.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (isImeVisible) {
                    item(key = "ime_bottom_spacer") {
                        Spacer(Modifier.height(400.dp))
                    }
                }
            }
        }
    }

    if (showPlanSinkingDialog && currentEval != null) {
        val defaultName = when (uiState.purchaseKind) {
            PurchaseKind.VEHICLE -> "Vehicle Down Payment"
            PurchaseKind.ESSENTIAL_NEED -> "Essential Upgrade"
            else -> "Planned Purchase"
        }
        val defaultCost = if (uiState.purchaseKind == PurchaseKind.VEHICLE) {
            currentEval.purchaseAmount * 0.20
        } else {
            currentEval.purchaseAmount
        }
        val activeWait = if (uiState.whatIfUseAccelerated70) {
            currentEval.finalWaitMonthsStretched
        } else {
            currentEval.finalWaitMonthsNormal
        }
        val defaultMonths = (activeWait ?: 12).coerceIn(3, 60)

        var fundName by remember(showPlanSinkingDialog) { mutableStateOf(defaultName) }
        var fundMonths by remember(showPlanSinkingDialog) { mutableStateOf(defaultMonths.toString()) }
        val monthsVal = fundMonths.toIntOrNull()?.coerceAtLeast(1) ?: 12
        val bucket = if (uiState.purchaseKind == PurchaseKind.ESSENTIAL_NEED) ExpenseBucket.NEEDS else ExpenseBucket.WANTS

        AlertDialog(
            onDismissRequest = { showPlanSinkingDialog = false },
            title = { Text("Save as Sinking Fund") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Break ${fmt(defaultCost, currency)} into a monthly reserve so you stay on track.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedTextField(
                        value = fundName,
                        onValueChange = { fundName = it },
                        label = { Text("Goal / Item Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = fundMonths,
                        onValueChange = { fundMonths = it.filter { ch -> ch.isDigit() }.take(3) },
                        label = { Text("Target months") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        "Monthly reserve: ${fmt(defaultCost / monthsVal.toDouble(), currency)}/mo",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.savePurchaseAsSinkingFund(
                            name = fundName,
                            cost = defaultCost,
                            months = monthsVal,
                            bucket = bucket
                        )
                        showPlanSinkingDialog = false
                    },
                    enabled = fundName.isNotBlank() && (fundMonths.toIntOrNull() ?: 0) > 0
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPlanSinkingDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showLocationPermissionRationaleDialog) {
        LocationPermissionRationaleDialog(
            onDismiss = { showLocationPermissionRationaleDialog = false }
        )
    }

    if (showSetupDobPicker) {
        BirthdatePickerDialog(
            initialDate = uiState.quickSetup.birthdate,
            onDismiss = { showSetupDobPicker = false },
            onConfirm = { picked ->
                viewModel.onSetupBirthdateSelected(picked)
                showSetupDobPicker = false
            }
        )
    }
}

@Composable
private fun HabitMetricLine(
    label: String,
    amount: Double,
    currency: String,
    actualPct: Double,
    targetPct: Double,
    higherIsGood: Boolean,
    hasBaseline: Boolean,
    goodColor: Color,
    badColor: Color
) {
    val displayPct = actualPct.roundToInt()
    val isGood = if (!hasBaseline) true else if (higherIsGood) actualPct >= targetPct else actualPct <= targetPct
    val relativeDiff = if (hasBaseline && targetPct > 0.0) abs(actualPct - targetPct) / targetPct else 0.0
    val isExtreme = hasBaseline && relativeDiff >= 0.15
    val pctColor = if (!hasBaseline) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else if (isGood) {
        goodColor
    } else {
        badColor
    }

    Text(
        text = buildAnnotatedString {
            append("• $label: ${fmt(amount, currency)}/mo ")
            withStyle(
                SpanStyle(
                    color = pctColor,
                    fontWeight = if (isExtreme) FontWeight.Bold else FontWeight.Medium
                )
            ) {
                append("($displayPct%)")
            }
        },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun HealthOverviewCard(
    snapshot: FinBrainSnapshot,
    currency: String,
    onNavigateToConfig: (() -> Unit)?
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Financial Health Snapshot",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                val (runwayBg, runwayFg) = when (snapshot.health.emergencyRunwaySeverity) {
                    HealthSeverity.HEALTHY -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
                    HealthSeverity.WARNING -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
                    HealthSeverity.CRITICAL -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
                }
                Surface(
                    color = runwayBg,
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        text = "${String.format("%.1f", snapshot.health.emergencyRunwayMonths)} / 7.0 mo Runway",
                        style = MaterialTheme.typography.labelMedium,
                        color = runwayFg,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
            val wallet = snapshot.walletHistory.currentWallet
            Text(
                text = if (wallet >= 0.0) {
                    "Wants Wallet: ${fmt(wallet, currency)}"
                } else {
                    "Wants Wallet Debt: -${fmt(-wallet, currency)}"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (wallet >= 0.0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.Medium
            )
            Text(
                "Monthly Wants Allowance: ${fmt(snapshot.effectiveWants50, currency)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val thisMonthWants = snapshot.currentMonthAggregate.wants
            val progress = if (snapshot.effectiveWants50 > 0.0) {
                (thisMonthWants / snapshot.effectiveWants50).toFloat().coerceIn(0f, 1f)
            } else 0f
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            Text(
                "This month's Wants spent: ${fmt(thisMonthWants, currency)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (snapshot.upcomingBillsRemainingThisMonth > 0.0) {
                Text(
                    "Upcoming bills reserved this month: ${fmt(snapshot.upcomingBillsRemainingThisMonth, currency)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            val totalSinking = snapshot.monthlySinkingNeeds + snapshot.monthlySinkingWants
            if (totalSinking > 0.0) {
                Text(
                    "Monthly Sinking Funds set aside: ${fmt(totalSinking, currency)}/mo",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (onNavigateToConfig != null) {
                Text(
                    text = "No sinking funds set (annual bills aren't reserved yet) · Set up →",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable { onNavigateToConfig() }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickSetupCard(
    draft: QuickSetupDraft,
    currency: String,
    trackedLiquidCash: Double,
    onOpenDatePicker: () -> Unit,
    onCityQueryChange: (String) -> Unit,
    onSelectCity: (com.pennywiseai.tracker.domain.finbrain.WorldCityEntry) -> Unit,
    onSelectManualTier: (CityTier) -> Unit,
    onDetectCity: () -> Unit,
    onLiquidCashChange: (String) -> Unit,
    onUseTrackedCash: () -> Unit,
    onActivate: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        val shakeOffset = remember { Animatable(0f) }
        LaunchedEffect(draft.validationAttempt) {
            if (draft.validationAttempt > 0) {
                val offsets = listOf(-14f, 14f, -10f, 10f, -6f, 6f, 0f)
                for (target in offsets) {
                    shakeOffset.animateTo(target, animationSpec = tween(durationMillis = 45))
                }
            }
        }
        val dobColor = if (draft.isBirthdateMissing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
        val dobSubColor = if (draft.isBirthdateMissing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant

        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Quick Setup · Financial Brain", style = MaterialTheme.typography.titleMedium)
            Text(
                "Three quick inputs calibrate your Age bracket, City Cost Tier, and Emergency Cash Runway.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .let { if (draft.isBirthdateMissing) it.offset { IntOffset(shakeOffset.value.roundToInt(), 0) } else it },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Birthdate", style = MaterialTheme.typography.titleSmall, color = dobColor)
                    Text(
                        draft.birthdate?.format(DateTimeFormatter.ofPattern("dd/MM/yyyy")) ?: "Tap to choose",
                        style = MaterialTheme.typography.bodyMedium,
                        color = dobSubColor
                    )
                }
                OutlinedButton(
                    onClick = onOpenDatePicker,
                    border = if (draft.isBirthdateMissing) {
                        BorderStroke(1.dp, MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.outlinedButtonBorder(enabled = true)
                    },
                    colors = if (draft.isBirthdateMissing) {
                        ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.outlinedButtonColors()
                    }
                ) {
                    Text(if (draft.birthdate == null) "Select Date" else "Change")
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .let { if (draft.isCityMissing) it.offset { IntOffset(shakeOffset.value.roundToInt(), 0) } else it },
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = draft.cityQuery,
                    onValueChange = onCityQueryChange,
                    label = { Text("Search your city") },
                    isError = draft.isCityMissing,
                    supportingText = if (draft.isCityMissing) {
                        { Text("Select a city, tap Auto-detect City, or choose an Other tier below") }
                    } else null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (draft.citySuggestions.isNotEmpty()) {
                    Surface(tonalElevation = 2.dp, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) {
                        Column {
                            draft.citySuggestions.forEach { entry ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectCity(entry) }
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("${entry.city}, ${entry.country}", style = MaterialTheme.typography.bodyMedium)
                                    Text("Tier ${entry.tier.level}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
                OutlinedButton(
                    onClick = onDetectCity,
                    enabled = !draft.isDetectingCity,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.LocationOn, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(if (draft.isDetectingCity) "Detecting..." else "Auto-detect City")
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CityTier.entries.forEach { tier ->
                        FilterChip(
                            selected = draft.useManualTier && draft.manualTier == tier,
                            onClick = { onSelectManualTier(tier) },
                            label = { Text("Other · Tier ${tier.level}") }
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .let { if (draft.isLiquidCashMissing) it.offset { IntOffset(shakeOffset.value.roundToInt(), 0) } else it },
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = draft.liquidCashInput,
                    onValueChange = onLiquidCashChange,
                    label = { Text("Total Liquid Cash ($currency)") },
                    isError = draft.isLiquidCashMissing,
                    supportingText = if (draft.isLiquidCashMissing) {
                        { Text("Enter your liquid cash amount or tap Calculate from app data") }
                    } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(onClick = onUseTrackedCash, modifier = Modifier.fillMaxWidth()) {
                    Text("Calculate from app data (${fmt(trackedLiquidCash, currency)})")
                }
            }

            draft.statusMessage?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }

            Button(
                onClick = onActivate,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Activate Financial Brain")
            }
        }
    }
}

private fun fmt(amount: Double, currency: String): String =
    CurrencyFormatter.formatCurrency(BigDecimal.valueOf(amount), currency)

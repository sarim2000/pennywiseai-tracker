package com.pennywiseai.tracker.presentation.finbrain

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.domain.finbrain.BudgetingModelCatalog
import com.pennywiseai.tracker.domain.finbrain.BudgetingModelId
import com.pennywiseai.tracker.domain.finbrain.CityTier
import com.pennywiseai.tracker.domain.finbrain.ExpenseBucket
import com.pennywiseai.tracker.domain.finbrain.FinBrainConstants
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.FOREGROUND_LOCATION_PERMISSIONS
import com.pennywiseai.tracker.utils.LocationPermissionRationaleDialog
import com.pennywiseai.tracker.utils.findFragmentActivity
import com.pennywiseai.tracker.utils.hasForegroundLocationPermission
import com.pennywiseai.tracker.utils.shouldShowForegroundLocationRationale
import kotlinx.coroutines.delay
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FinancialBrainConfigScreen(
    onNavigateBack: () -> Unit,
    onNavigateToEligibility: (() -> Unit)?,
    onNavigateToCategories: () -> Unit,
    scrollToAlerts: Boolean = false,
    viewModel: FinancialBrainConfigViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val profile = uiState.profile
    val snapshot = uiState.snapshot
    val currency = snapshot?.currencyCode ?: "INR"

    var showBirthdatePicker by rememberSaveable { mutableStateOf(false) }
    var showLocationPermissionRationaleDialog by rememberSaveable { mutableStateOf(false) }
    var showAddSinkingFundDialog by rememberSaveable { mutableStateOf(false) }
    var sfDraftName by rememberSaveable { mutableStateOf("") }
    var sfDraftCost by rememberSaveable { mutableStateOf("") }
    var sfDraftMonths by rememberSaveable { mutableStateOf("24") }
    var sfDraftIsEssential by rememberSaveable { mutableStateOf(false) }
    var liquidCashText by remember(profile.liquidCash) {
        mutableStateOf(profile.liquidCash?.toLong()?.toString().orEmpty())
    }

    val isImeVisible = WindowInsets.isImeVisible
    val liquidCashRequester = remember { BringIntoViewRequester() }
    var liquidCashFocused by remember { mutableStateOf(false) }

    val alertsRequester = remember { BringIntoViewRequester() }
    val alertsIndex = if (uiState.isDemoMode) 6 else 5
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = if (scrollToAlerts) alertsIndex else 0
    )

    LaunchedEffect(scrollToAlerts, uiState.isDemoMode) {
        if (scrollToAlerts) {
            val target = if (uiState.isDemoMode) 6 else 5
            listState.scrollToItem(target)
            delay(100)
            alertsRequester.bringIntoView()
        }
    }

    LaunchedEffect(liquidCashFocused, isImeVisible) {
        if (liquidCashFocused && isImeVisible) {
            delay(180)
            liquidCashRequester.bringIntoView()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.setEnabled(true)
        } else {
            Toast.makeText(
                context,
                context.getString(R.string.settings_financial_brain_needs_permission),
                Toast.LENGTH_LONG
            ).show()
            viewModel.setEnabled(true)
        }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        if (hasForegroundLocationPermission(context)) {
            viewModel.detectCityFromLocation()
        } else {
            showLocationPermissionRationaleDialog = true
        }
    }

    LaunchedEffect(uiState.statusMessage) {
        val msg = uiState.statusMessage
        if (!msg.isNullOrBlank()) {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            viewModel.clearStatusMessage()
        }
    }

    PennyWiseScaffold(
        title = stringResource(R.string.settings_financial_brain_config_title),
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
            if (onNavigateToEligibility != null) {
                IconButton(onClick = onNavigateToEligibility) {
                    Icon(
                        imageVector = Icons.Default.Calculate,
                        contentDescription = stringResource(R.string.settings_financial_brain_title)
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
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Demo Mode Brain Profile",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                                Text(
                                    text = "Changes here affect only Demo Mode and never overwrite your real profile.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.85f)
                                )
                            }
                            TextButton(onClick = viewModel::resetDemoProfile) {
                                Text("Reset Demo")
                            }
                        }
                    }
                }
            }

            // Master switch + Online enrichment
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Enable Financial Brain", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Wants Wallet simulation, Purchase Eligibility & proactive alerts.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = profile.enabled,
                                onCheckedChange = { enable ->
                                    val needsNotifPermission = enable &&
                                        !uiState.isDemoMode &&
                                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.POST_NOTIFICATIONS
                                        ) != PackageManager.PERMISSION_GRANTED
                                    if (needsNotifPermission) {
                                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        viewModel.setEnabled(enable)
                                    }
                                }
                            )
                        }

                        HorizontalDivider()

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(
                                        imageVector = if (profile.onlineEnrichmentEnabled && uiState.hasInternetConnection) {
                                            Icons.Default.CloudQueue
                                        } else {
                                            Icons.Default.CloudOff
                                        },
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Text("Online City & FX Enrichment", style = MaterialTheme.typography.titleSmall)
                                }
                                Text(
                                    "Uses public Numbeo city indices & FX rates when online.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = profile.onlineEnrichmentEnabled,
                                onCheckedChange = viewModel::setOnlineEnrichmentEnabled
                            )
                        }

                        if (!uiState.isDemoMode && profile.onlineEnrichmentEnabled) {
                            OutlinedButton(
                                onClick = viewModel::refreshOnlineIndicesNow,
                                enabled = !uiState.isRefreshingOnline,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(8.dp))
                                Text(if (uiState.isRefreshingOnline) "Refreshing..." else "Refresh City & FX Data")
                            }
                        }
                    }
                }
            }

            // Profile setup: Birthdate, City / Tier, Liquid Cash
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Your Financial Profile", style = MaterialTheme.typography.titleMedium)

                        // Birthdate
                        val dobFormatted = profile.birthdate?.format(DateTimeFormatter.ISO_LOCAL_DATE) ?: "Not set"
                        val ageLabel = profile.birthdate?.let { "Age ${profile.ageAt(LocalDate.now())}" } ?: "Required"
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text("Birthdate ($ageLabel)", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    dobFormatted,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            OutlinedButton(onClick = { showBirthdatePicker = true }) {
                                Text(if (profile.birthdate == null) "Set Date" else "Change")
                            }
                        }

                        HorizontalDivider()

                        // City search + tier
                        Text("City & Living Cost Tier", style = MaterialTheme.typography.titleSmall)
                        OutlinedTextField(
                            value = uiState.cityQuery,
                            onValueChange = viewModel::onCityQueryChanged,
                            label = { Text("Search your city") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (uiState.citySuggestions.isNotEmpty()) {
                            Surface(
                                tonalElevation = 2.dp,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column {
                                    uiState.citySuggestions.forEach { entry ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { viewModel.selectWorldCity(entry) }
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text("${entry.city}, ${entry.country}", style = MaterialTheme.typography.bodyMedium)
                                                val coli = entry.costOfLivingIndex?.let { "COLI ${it.toInt()}" } ?: "Tier ${entry.tier.level}"
                                                Text(coli, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            Text(
                                                "Tier ${entry.tier.level}",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                        HorizontalDivider()
                                    }
                                }
                            }
                        }

                        if (!uiState.isDemoMode) {
                            OutlinedButton(
                                onClick = {
                                    if (hasForegroundLocationPermission(context)) {
                                        viewModel.detectCityFromLocation()
                                    } else if (shouldShowForegroundLocationRationale(context.findFragmentActivity())) {
                                        showLocationPermissionRationaleDialog = true
                                    } else {
                                        locationPermissionLauncher.launch(FOREGROUND_LOCATION_PERMISSIONS)
                                    }
                                },
                                enabled = !uiState.isDetectingCity,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.LocationOn, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(6.dp))
                                Text(if (uiState.isDetectingCity) "Detecting city..." else "Auto-detect City")
                            }
                        }

                        val snap = profile.cityCostSnapshot
                        Text(
                            text = if (profile.isManualTier) {
                                "Manual selection: Tier ${profile.cityTier.level}"
                            } else if (!profile.cityName.isNullOrBlank()) {
                                val idx = snap?.costOfLivingIndex?.let { " · COLI ${it.toInt()}" }.orEmpty()
                                "Active: ${profile.cityName}, ${profile.cityCountry.orEmpty()} (Tier ${profile.cityTier.level}$idx)"
                            } else {
                                "Or pick \"Other\" tier directly:"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CityTier.entries.forEach { tier ->
                                FilterChip(
                                    selected = profile.cityTier == tier,
                                    onClick = { viewModel.selectOtherManualTier(tier) },
                                    label = {
                                        Text(
                                            when (tier) {
                                                CityTier.TIER_1 -> "Tier 1 (High Cost)"
                                                CityTier.TIER_2 -> "Tier 2 (Mid Cost)"
                                                CityTier.TIER_3 -> "Tier 3 (Low Cost)"
                                            }
                                        )
                                    }
                                )
                            }
                        }

                        HorizontalDivider()

                        // Liquid Cash
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .bringIntoViewRequester(liquidCashRequester),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text("Liquid Cash Available", style = MaterialTheme.typography.titleSmall)
                            OutlinedTextField(
                                value = liquidCashText,
                                onValueChange = { raw ->
                                    val cleaned = raw.filter { it.isDigit() || it == '.' }
                                    liquidCashText = cleaned
                                    viewModel.setLiquidCash(cleaned.toDoubleOrNull())
                                },
                                label = { Text("Liquid Cash ($currency)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onFocusChanged { liquidCashFocused = it.isFocused }
                            )
                            OutlinedButton(
                                onClick = {
                                    viewModel.useTrackedAppLiquidCash()
                                    liquidCashText = uiState.trackedLiquidCash.toLong().toString()
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                val formattedTracked = CurrencyFormatter.formatCurrency(
                                    BigDecimal.valueOf(uiState.trackedLiquidCash),
                                    currency
                                )
                                Text("Calculate from app data ($formattedTracked)")
                            }
                        }
                    }
                }
            }

            // Budgeting Models
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Budgeting Model", style = MaterialTheme.typography.titleMedium)
                        val inrRate = snapshot?.inrPerCurrencyUnit ?: 1.0
                        val exampleIncome = snapshot?.baseline?.avgIncome?.takeIf { it > 0.0 } ?: 100_000.0
                        val exampleInr = exampleIncome * inrRate
                        val age = profile.ageAt(LocalDate.now())
                        val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f

                        uiState.allModels.forEach { spec ->
                            val selected = profile.activeModel == spec.id
                            val isSelectedLight = selected && !isDark
                            val breakdown = BudgetingModelCatalog.resolveRatios(
                                modelId = spec.id,
                                age = age,
                                monthlyNetIncomeInr = exampleInr,
                                cityTier = profile.cityTier,
                                cityColi = profile.cityCostSnapshot?.costOfLivingIndex
                            )
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                tonalElevation = if (selected) 3.dp else 0.dp,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                },
                                contentColor = if (isSelectedLight) Color.White else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { viewModel.selectModel(spec.id) }
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        RadioButton(
                                            selected = selected,
                                            onClick = { viewModel.selectModel(spec.id) },
                                            colors = if (isSelectedLight) {
                                                RadioButtonDefaults.colors(
                                                    selectedColor = Color.White,
                                                    unselectedColor = Color.White.copy(alpha = 0.7f)
                                                )
                                            } else {
                                                RadioButtonDefaults.colors()
                                            }
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                spec.title,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = if (isSelectedLight) Color.White else MaterialTheme.colorScheme.onSurface
                                            )
                                            Text(
                                                "${(breakdown.needsRatio * 100).roundToInt()}% Needs · " +
                                                    "${(breakdown.wantsRatio * 100).roundToInt()}% Wants · " +
                                                    "${(breakdown.investmentsRatio * 100).roundToInt()}% Investments",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (isSelectedLight) Color.White else MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                    Text(
                                        spec.description,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (isSelectedLight) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    val formattedExampleIncome = CurrencyFormatter.formatCurrency(BigDecimal.valueOf(exampleIncome), currency)
                                    val exNeeds = CurrencyFormatter.formatCurrency(BigDecimal.valueOf(exampleIncome * breakdown.needsRatio), currency)
                                    val exWants = CurrencyFormatter.formatCurrency(BigDecimal.valueOf(exampleIncome * breakdown.wantsRatio), currency)
                                    val exInv = CurrencyFormatter.formatCurrency(BigDecimal.valueOf(exampleIncome * breakdown.investmentsRatio), currency)

                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = "On $formattedExampleIncome/mo: $exNeeds Needs, $exWants Wants and $exInv Investments.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = if (isSelectedLight) Color.White else MaterialTheme.colorScheme.onSurface
                                    )
                                    if (breakdown.adjustments.isNotEmpty()) {
                                        Spacer(Modifier.height(4.dp))
                                        breakdown.adjustments.forEach { adj ->
                                            val nPct = (adj.needsDelta * 100).roundToInt()
                                            val wPct = (adj.wantsDelta * 100).roundToInt()
                                            val iPct = (adj.investmentsDelta * 100).roundToInt()
                                            val hasDeltas = nPct != 0 || wPct != 0 || iPct != 0
                                            Text(
                                                if (hasDeltas) {
                                                    "• ${adj.label}: ${formatSignedPct(nPct)} N, ${formatSignedPct(wPct)} W, ${formatSignedPct(iPct)} I"
                                                } else {
                                                    "• ${adj.label}"
                                                },
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = if (isSelectedLight) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // CapEx / Sinking Funds
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Sinking Funds (Big Irregular Expenses)", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Break irregular upgrades or annual renewals (phone, laptop, insurance, vehicle service, trips) into monthly depreciation (Cost ÷ Months) inside Financial Brain. Separate from Budgets → Goals.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        if (profile.sinkingFunds.isNotEmpty()) {
                            val totalMonthly = profile.sinkingFunds.sumOf { it.monthlyContribution }
                            Text(
                                "Monthly reserve total: ${CurrencyFormatter.formatCurrency(BigDecimal.valueOf(totalMonthly), currency)}/mo",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                            profile.sinkingFunds.forEach { item ->
                                Surface(
                                    tonalElevation = 1.dp,
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                "${item.name} (${if (item.bucket == ExpenseBucket.NEEDS) "Essential" else "Lifestyle"})",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium
                                            )
                                            val costStr = CurrencyFormatter.formatCurrency(BigDecimal.valueOf(item.replacementCost), currency)
                                            val moStr = CurrencyFormatter.formatCurrency(BigDecimal.valueOf(item.monthlyContribution), currency)
                                            Text(
                                                "$costStr ÷ ${item.lifespanMonths} mo = $moStr/mo",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        IconButton(onClick = { viewModel.removeSinkingFund(item.id) }) {
                                            Icon(Icons.Default.DeleteOutline, contentDescription = "Remove ${item.name}")
                                        }
                                    }
                                }
                            }
                        }

                        val isInr = currency.equals("INR", ignoreCase = true)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(
                                Triple("Phone Upgrade", if (isInr) "60000" else "1000", "36" to false),
                                Triple("Laptop", if (isInr) "96000" else "1400", "48" to true),
                                Triple("Annual Insurance", if (isInr) "24000" else "720", "12" to true),
                                Triple("Vehicle Service", if (isInr) "12000" else "480", "12" to true),
                                Triple("Annual Trip", if (isInr) "60000" else "1200", "12" to false)
                            ).forEach { (presetName, presetCost, monthsAndNeed) ->
                                FilterChip(
                                    selected = false,
                                    onClick = {
                                        sfDraftName = presetName
                                        sfDraftCost = presetCost
                                        sfDraftMonths = monthsAndNeed.first
                                        sfDraftIsEssential = monthsAndNeed.second
                                        showAddSinkingFundDialog = true
                                    },
                                    label = { Text("+ $presetName") }
                                )
                            }
                        }

                        OutlinedButton(
                            onClick = {
                                sfDraftName = ""
                                sfDraftCost = ""
                                sfDraftMonths = "24"
                                sfDraftIsEssential = false
                                showAddSinkingFundDialog = true
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Add Custom Sinking Fund")
                        }
                    }
                }
            }

            // Categories
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Category Defaults", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Every expense transaction already carries a mandatory NEEDS or WANTS tag. Customize default category tags directly in Categories.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(onClick = onNavigateToCategories, modifier = Modifier.fillMaxWidth()) {
                            Text("Manage Category Defaults")
                        }
                    }
                }
            }

            // Alert toggles
            item(key = "proactive_alerts") {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier
                        .fillMaxWidth()
                        .bringIntoViewRequester(alertsRequester)
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Proactive Alert Rules", style = MaterialTheme.typography.titleMedium)
                        val alerts = profile.alerts
                        AlertToggleRow("Critical Health & Overshoot Alerts", "Instant check on low runway (<3/7 mo), Wants debt, and >65% Needs.", alerts.criticalEnabled) {
                            viewModel.updateAlertToggles(alerts.copy(criticalEnabled = it))
                        }
                        AlertToggleRow("Mid-Month Pacing Advisories", "Daily morning check after day 15 if Wants >= 75% or Investments fall behind.", alerts.midMonthEnabled) {
                            viewModel.updateAlertToggles(alerts.copy(midMonthEnabled = it))
                        }
                        AlertToggleRow("Extra Idle Cash Prompts", "Flags surplus cash exceeding 7-month Emergency Fund + Wants Wallet.", alerts.idleCashEnabled) {
                            viewModel.updateAlertToggles(alerts.copy(idleCashEnabled = it))
                        }
                        AlertToggleRow("Positive Reinforcement Milestones", "Celebrates clearing Wants debt or strong mid-month savings pace.", alerts.positiveEnabled) {
                            viewModel.updateAlertToggles(alerts.copy(positiveEnabled = it))
                        }
                        AlertToggleRow("1st-of-Month Financial Scorecard", "Monthly recap between day 1 and day 3.", alerts.scorecardEnabled) {
                            viewModel.updateAlertToggles(alerts.copy(scorecardEnabled = it))
                        }
                    }
                }
            }

            // Hardcoded guardrails
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Fixed Financial Guardrails", style = MaterialTheme.typography.titleSmall)
                        Text("• Trailing baseline window: ${FinBrainConstants.TRAILING_MONTHS_BASELINE} months (partial current month excluded)", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("• Emergency runway target: ${FinBrainConstants.EMERGENCY_RUNWAY_TARGET_MONTHS} mo Needs (redline ${FinBrainConstants.EMERGENCY_RUNWAY_CRITICAL_MONTHS} mo)", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("• Positive Wants rollover limit: ${FinBrainConstants.POSITIVE_WANTS_ROLLOVER_CAP_MONTHS} months of base Wants (excess sweeps to Investments)", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("• Idle cash buffer: max(15% net income, ₹10,000 eq.)", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }

    if (showAddSinkingFundDialog) {
        val costNum = sfDraftCost.toDoubleOrNull() ?: 0.0
        val monthsNum = sfDraftMonths.toIntOrNull()?.coerceAtLeast(1) ?: 1
        AlertDialog(
            onDismissRequest = { showAddSinkingFundDialog = false },
            title = { Text("Add Sinking Fund") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = sfDraftName,
                        onValueChange = { sfDraftName = it },
                        label = { Text("Item Name (e.g. Phone, Insurance)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = sfDraftCost,
                        onValueChange = { raw -> sfDraftCost = raw.filter { it.isDigit() || it == '.' } },
                        label = { Text("Replacement Cost ($currency)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = sfDraftMonths,
                        onValueChange = { raw -> sfDraftMonths = raw.filter { it.isDigit() }.take(3) },
                        label = { Text("Lifespan / Replace every (months)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Essential Fixed Bill (Needs)", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Turn on for insurance, repairs, work tools; off for phones/trips (Wants).",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = sfDraftIsEssential, onCheckedChange = { sfDraftIsEssential = it })
                    }
                    if (costNum > 0.0 && (sfDraftMonths.toIntOrNull() ?: 0) > 0) {
                        Text(
                            "Monthly accrual: ${CurrencyFormatter.formatCurrency(BigDecimal.valueOf(costNum / monthsNum.toDouble()), currency)}/mo",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.addSinkingFund(
                            name = sfDraftName,
                            replacementCost = costNum,
                            lifespanMonths = monthsNum,
                            bucket = if (sfDraftIsEssential) ExpenseBucket.NEEDS else ExpenseBucket.WANTS
                        )
                        showAddSinkingFundDialog = false
                    },
                    enabled = sfDraftName.isNotBlank() && costNum > 0.0 && (sfDraftMonths.toIntOrNull() ?: 0) > 0
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showAddSinkingFundDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showLocationPermissionRationaleDialog) {
        LocationPermissionRationaleDialog(
            onDismiss = { showLocationPermissionRationaleDialog = false }
        )
    }

    if (showBirthdatePicker) {
        BirthdatePickerDialog(
            initialDate = profile.birthdate,
            onDismiss = { showBirthdatePicker = false },
            onConfirm = { picked ->
                viewModel.setBirthdate(picked)
                showBirthdatePicker = false
            }
        )
    }
}

@Composable
private fun AlertToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun formatSignedPct(value: Int): String = if (value >= 0) "+$value%" else "$value%"

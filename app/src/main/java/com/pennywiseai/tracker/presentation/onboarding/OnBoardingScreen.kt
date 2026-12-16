package com.pennywiseai.tracker.presentation.onboarding

import android.Manifest
import android.content.Intent
import android.app.LocaleConfig
import android.app.LocaleManager
import android.os.Build
import android.os.LocaleList
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
// TextFieldDefaults already imported above
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.preferences.HomeSection
import com.pennywiseai.tracker.ui.components.HomeSectionListEditor
import com.pennywiseai.tracker.ui.theme.isDarkTheme
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.income
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.findFragmentActivity
import java.text.Collator
import java.util.Currency
import java.util.Locale

@Composable
fun OnBoardingScreen(
    onOnboardingComplete: () -> Unit,
    onSetupEmailSync: () -> Unit = {},
    viewModel: OnBoardingViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    val activity = remember(context) { context.findFragmentActivity() }
    val lifecycleOwner = LocalLifecycleOwner.current
    val runWithNotificationPermission = com.pennywiseai.tracker.ui.components.rememberNotificationPermissionThenRun()

    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshDetectionStatuses()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val stepOrder = remember {
        OnBoardingStep.entries.toList()
    }
    Scaffold(
        bottomBar = {
            OnBoardingBottomBar(
                uiState = uiState,
                onBack = { viewModel.goToPreviousStep() },
                onNext = {
                    when (uiState.currentStep) {
                        OnBoardingStep.WELCOME -> viewModel.goToNextStep()
                        OnBoardingStep.PERMISSIONS -> viewModel.goToNextStep()
                        OnBoardingStep.SMS_SCAN -> viewModel.goToNextStep()
                        OnBoardingStep.ACCOUNT_SETUP -> viewModel.goToNextStep()
                        OnBoardingStep.HOME_CUSTOMIZATION -> {
                            viewModel.completeOnboarding(onOnboardingComplete)
                        }
                    }
                },
                onSkip = {
                    when (uiState.currentStep) {
                        OnBoardingStep.PERMISSIONS -> {
                            viewModel.skipSmsPermission()
                            viewModel.goToNextStep()
                        }
                        OnBoardingStep.SMS_SCAN -> viewModel.goToNextStep()
                        OnBoardingStep.ACCOUNT_SETUP -> viewModel.goToNextStep()
                        OnBoardingStep.HOME_CUSTOMIZATION -> {
                            viewModel.completeOnboarding(onOnboardingComplete)
                        }
                        else -> viewModel.goToNextStep()
                    }
                },
                onStartScan = {
                    runWithNotificationPermission {
                        if (activity != null) {
                            viewModel.startSmsScanWithAuth(activity)
                        } else {
                            viewModel.startSmsScan()
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        AnimatedContent(
            targetState = uiState.currentStep,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            transitionSpec = {
                val targetIndex = stepOrder.indexOf(targetState)
                val initialIndex = stepOrder.indexOf(initialState)
                if (targetIndex > initialIndex) {
                    slideInHorizontally { it } togetherWith slideOutHorizontally { -it }
                } else {
                    slideInHorizontally { -it } togetherWith slideOutHorizontally { it }
                }
            },
            label = "onboarding_step"
        ) { step ->
            when (step) {
                OnBoardingStep.WELCOME -> WelcomeStep(
                    uiState = uiState,
                    viewModel = viewModel
                )
                OnBoardingStep.PERMISSIONS -> PermissionsStep(
                    uiState = uiState,
                    onPermissionResult = { viewModel.onSmsPermissionResult(it) },
                    onSetupEmailSync = onSetupEmailSync,
                    onOpenNotificationSettings = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        }
                    }
                )
                OnBoardingStep.SMS_SCAN -> SmsScanStep(uiState = uiState)
                OnBoardingStep.ACCOUNT_SETUP -> AccountSetupStep(
                    uiState = uiState,
                    onSelectAccount = { viewModel.selectAccount(it) }
                )
                OnBoardingStep.HOME_CUSTOMIZATION -> HomeCustomizationStep(
                    layout = uiState.homeSectionLayout,
                    onMoveSection = viewModel::moveHomeSection,
                    onSetSectionVisible = viewModel::setHomeSectionVisible
                )
            }
        }
    }
}

@Composable
private fun WelcomeStep(
    uiState: OnBoardingUiState,
    viewModel: OnBoardingViewModel
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .overScrollVertical()
            .verticalScroll(rememberScrollState())
            .padding(Spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Image(
            painter = painterResource(id = R.mipmap.ic_launcher_foreground),
            contentDescription = stringResource(R.string.onboarding_logo_cd),
            modifier = Modifier
                .size(HERO_ICON_SIZE)
                .clip(CircleShape),
            contentScale = ContentScale.Crop
        )

        Spacer(modifier = Modifier.height(Spacing.xl))

        Text(
            text = stringResource(R.string.onboarding_welcome_title),
            style = MaterialTheme.typography.headlineLarge,
            textAlign = TextAlign.Center,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(Spacing.md))

        Text(
            text = stringResource(R.string.onboarding_welcome_body),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(Spacing.lg))

        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer
            ),
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(Spacing.md)) {
                Text(
                    text = stringResource(R.string.onboarding_setup_heading),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Spacer(modifier = Modifier.height(Spacing.sm))
                Text(
                    text = stringResource(R.string.onboarding_setup_steps),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }

        // ponytail: per-app language is framework-only on Android 13+ (same as Settings);
        // older versions keep following the device language.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Spacer(modifier = Modifier.height(Spacing.lg))
            LanguagePicker()
        }

        Spacer(modifier = Modifier.height(Spacing.lg))

        Text(
            text = stringResource(R.string.onboarding_currency_title),
            style = MaterialTheme.typography.titleMedium
        )

        Spacer(modifier = Modifier.height(Spacing.sm))

        OnboardingPicker(
            options = viewModel.currencies,
            selected = uiState.selectedCurrency,
            label = ::currencyLabel,
            onSelect = viewModel::selectCurrency,
            supportingText = stringResource(R.string.onboarding_currency_hint)
        )
    }
}

/** Defaults to the device language; picking one sets the per-app locale and recreates the activity. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun LanguagePicker() {
    val context = LocalContext.current
    val localeManager = remember { context.getSystemService(LocaleManager::class.java) }
    val languages = remember {
        val supported = LocaleConfig(context).supportedLocales ?: LocaleList.getEmptyLocaleList()
        // Debug builds also list the en-XA / ar-XB pseudolocales.
        val locales = (0 until supported.size()).map { supported[it] }.filter { it.country !in PSEUDO_REGIONS }
        val multiRegion = locales.groupBy { it.language }.filterValues { it.size > 1 }.keys
        // Region only where a language has several variants (pt-BR / pt-PT).
        listOf<Pair<Locale?, String>>(null to "") + locales
            .map { it to (if (it.language in multiRegion) it.getDisplayName(it) else it.getDisplayLanguage(it)).replaceFirstChar { c -> c.titlecase(it) } }
            .sortedWith(compareBy(Collator.getInstance()) { it.second })
    }
    val deviceLanguage = stringResource(R.string.onboarding_language_device)
    val current = localeManager.applicationLocales.takeUnless { it.isEmpty }?.get(0)
    Text(
        text = stringResource(R.string.settings_language_title),
        style = MaterialTheme.typography.titleMedium
    )
    Spacer(modifier = Modifier.height(Spacing.sm))
    OnboardingPicker(
        options = languages,
        selected = languages.firstOrNull { it.first == current } ?: languages.first(),
        label = { (locale, name) -> if (locale == null) deviceLanguage else name },
        onSelect = { (locale, _) ->
            localeManager.applicationLocales = locale?.let { LocaleList(it) } ?: LocaleList.getEmptyLocaleList()
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> OnboardingPicker(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    supportingText: String? = null
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it }
    ) {
        TextField(
            value = label(selected),
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            supportingText = supportingText?.let { { Text(it) } },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            shape = MaterialTheme.shapes.large,
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent
            )
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEachIndexed { index, option ->
                SelectableDropdownMenuItem(
                    selected = option == selected,
                    text = { Text(label(option)) },
                    onClick = {
                        expanded = false
                        onSelect(option)
                    },
                    shapes = MenuDefaults.itemShape(index, options.size),
                    colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                    selectedLeadingIcon = { Icon(Icons.Default.Check, contentDescription = null) }
                )
            }
        }
    }
}


@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PermissionsStep(
    uiState: OnBoardingUiState,
    onPermissionResult: (Boolean) -> Unit,
    onSetupEmailSync: () -> Unit,
    onOpenNotificationSettings: () -> Unit
) {
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val readSmsGranted = permissions[Manifest.permission.READ_SMS] == true
        onPermissionResult(readSmsGranted)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .overScrollVertical()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Top
    ) {
        Spacer(modifier = Modifier.height(Spacing.sm))

        Icon(
            imageVector = Icons.Filled.MailOutline,
            contentDescription = null,
            modifier = Modifier.size(64.dp),
            tint = MaterialTheme.colorScheme.primary
        )

        Spacer(modifier = Modifier.height(Spacing.md))

        Text(
            text = stringResource(R.string.onboarding_permission_title),
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(Spacing.sm))

        Text(
            text = stringResource(R.string.onboarding_permission_body),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(Spacing.md))

        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer
            ),
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(Spacing.md)) {
                Text(
                    text = stringResource(R.string.permission_privacy_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Spacer(modifier = Modifier.height(Spacing.xs))
                Text(
                    text = stringResource(R.string.permission_privacy_points),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }

        Spacer(modifier = Modifier.height(Spacing.md))

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            // 1. SMS Detection
            if (uiState.smsPermissionGranted) {
                DetectionEnabledBanner(
                    text = stringResource(R.string.onboarding_permission_granted)
                )
            } else {
                Button(
                    onClick = {
                        val permissions = mutableListOf(
                            Manifest.permission.READ_SMS,
                            Manifest.permission.RECEIVE_SMS
                        )
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        permissionLauncher.launch(permissions.toTypedArray())
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(
                        imageVector = Icons.Default.Sms,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.small)
                    )
                    Spacer(modifier = Modifier.width(Spacing.sm))
                    Text(stringResource(R.string.onboarding_enable_sms))
                }
            }

            // 2. Email Sync
            if (uiState.emailSyncConfigured) {
                DetectionEnabledBanner(
                    text = stringResource(R.string.onboarding_email_configured),
                    onClick = onSetupEmailSync
                )
            } else {
                OutlinedButton(
                    onClick = onSetupEmailSync,
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(
                        imageVector = Icons.Default.Email,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.small)
                    )
                    Spacer(modifier = Modifier.width(Spacing.sm))
                    Text(stringResource(R.string.onboarding_setup_email))
                }
            }

            // 3. App Notification Tracking
            if (uiState.notificationAccessGranted) {
                DetectionEnabledBanner(
                    text = stringResource(R.string.onboarding_notifications_enabled),
                    onClick = onOpenNotificationSettings
                )
            } else {
                OutlinedButton(
                    onClick = onOpenNotificationSettings,
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(
                        imageVector = Icons.Default.Notifications,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.small)
                    )
                    Spacer(modifier = Modifier.width(Spacing.sm))
                    Text(stringResource(R.string.onboarding_enable_notifications))
                }
            }
        }
    }
}

@Composable
private fun DetectionEnabledBanner(
    text: String,
    onClick: (() -> Unit)? = null
) {
    val incomeColor = MaterialTheme.colorScheme.income
    Card(
        colors = CardDefaults.cardColors(
            containerColor = incomeColor.copy(alpha = if (isDarkTheme()) 0.15f else 0.12f)
        ),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = incomeColor
            )
            Spacer(modifier = Modifier.width(Spacing.sm))
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = incomeColor
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SmsScanStep(uiState: OnBoardingUiState) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .overScrollVertical()
            .verticalScroll(rememberScrollState())
            .padding(Spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (uiState.isScanning) {
            LoadingIndicator(
                modifier = Modifier.size(Dimensions.Icon.emptyStateContainer)
            )

            Spacer(modifier = Modifier.height(Spacing.lg))

            Text(
                text = stringResource(R.string.onboarding_scan_in_progress),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(Spacing.md))

            if (uiState.scanTotal > 0) {
                val progress = uiState.scanProcessed.toFloat() / uiState.scanTotal.toFloat()
                LinearWavyProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(Spacing.sm))
                Text(
                    text = pluralStringResource(R.plurals.onboarding_scan_processed, uiState.scanTotal, uiState.scanProcessed, uiState.scanTotal),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (uiState.scanParsed > 0) {
                    Text(
                        text = pluralStringResource(R.plurals.onboarding_scan_found, uiState.scanParsed, uiState.scanParsed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                if (uiState.scanEstimatedRemaining > 0) {
                    val seconds = uiState.scanEstimatedRemaining / 1000
                    Text(
                        text = stringResource(R.string.onboarding_scan_remaining, seconds),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(Spacing.sm))
                Text(
                    text = stringResource(R.string.onboarding_scan_preparing),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else if (uiState.scanCompleted) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                modifier = Modifier.size(Dimensions.Icon.emptyStateContainer),
                tint = MaterialTheme.colorScheme.primary
            )

            Spacer(modifier = Modifier.height(Spacing.lg))

            Text(
                text = stringResource(R.string.onboarding_scan_complete),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(Spacing.md))

            if (uiState.scanSaved > 0) {
                Text(
                    text = pluralStringResource(R.plurals.onboarding_scan_saved, uiState.scanSaved, uiState.scanSaved, uiState.scanTotal),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text(
                    text = stringResource(R.string.onboarding_scan_none_found),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(Spacing.lg))
                MissingBankCard()
            }
        } else {
            // Not started yet
            Icon(
                imageVector = Icons.Filled.MailOutline,
                contentDescription = null,
                modifier = Modifier.size(Dimensions.Icon.emptyStateContainer),
                tint = MaterialTheme.colorScheme.primary
            )

            Spacer(modifier = Modifier.height(Spacing.lg))

            Text(
                text = stringResource(R.string.onboarding_scan_title),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(Spacing.md))

            val scanBodyText = when {
                uiState.smsPermissionGranted && uiState.emailSyncConfigured ->
                    stringResource(R.string.onboarding_scan_body)
                uiState.emailSyncConfigured ->
                    "We'll scan your synced emails to find bank transactions and set up your accounts automatically."
                else ->
                    "We'll scan your SMS messages to find bank transactions and set up your accounts automatically."
            }
            Text(
                text = scanBodyText,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Nothing parsed usually means an unsupported bank: point to the bank-support request. */
@Composable
private fun MissingBankCard() {
    val context = LocalContext.current
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(Spacing.md)) {
            Text(
                text = stringResource(R.string.onboarding_bank_missing_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Spacer(modifier = Modifier.height(Spacing.xs))
            Text(
                text = stringResource(R.string.onboarding_bank_missing_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            TextButton(
                onClick = {
                    // ponytail: no browser installed → ActivityNotFoundException is swallowed, nothing else to offer
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, BANK_REQUEST_URL.toUri())) }
                },
                modifier = Modifier.align(Alignment.End),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.onboarding_bank_missing_action))
            }
        }
    }
}

@Composable
private fun AccountSetupStep(
    uiState: OnBoardingUiState,
    onSelectAccount: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .overScrollVertical()
            .verticalScroll(rememberScrollState())
            .padding(Spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(Spacing.xl))

        if (uiState.accounts.isEmpty()) {
            Icon(
                imageVector = Icons.Filled.AccountBalance,
                contentDescription = null,
                modifier = Modifier.size(Dimensions.Icon.emptyStateContainer),
                tint = MaterialTheme.colorScheme.primary
            )

            Spacer(modifier = Modifier.height(Spacing.lg))

            Text(
                text = stringResource(R.string.onboarding_all_set),
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(Spacing.md))

            Text(
                text = stringResource(R.string.onboarding_no_accounts),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Text(
                text = stringResource(R.string.onboarding_main_account_title),
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(Spacing.md))

            Text(
                text = stringResource(R.string.onboarding_main_account_body),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(Spacing.lg))

            uiState.accounts.forEach { account ->
                val accountKey = "${account.bankName}_${account.accountLast4}"
                val isSelected = uiState.selectedAccountKey == accountKey

                // The muted "on" colour has to follow the container. Selecting a
                // row swaps its fill to primaryContainer, and onSurfaceVariant —
                // a colour paired with `surface` — then sat on it at almost no
                // contrast, making the masked digits vanish on the selected row.
                val mutedColor = if (isSelected) {
                    MaterialTheme.colorScheme.onPrimaryContainer.copy(
                        alpha = Dimensions.Alpha.subtitle
                    )
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }

                Card(
                    onClick = { onSelectAccount(accountKey) },
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSelected)
                            MaterialTheme.colorScheme.primaryContainer
                        else
                            MaterialTheme.colorScheme.surfaceContainerHigh
                    ),
                    border = if (isSelected) BorderStroke(
                        Spacing.xxs,
                        MaterialTheme.colorScheme.primary
                    ) else null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = Spacing.xs)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(Spacing.md)
                            .defaultMinSize(minHeight = Dimensions.Component.minTouchTarget),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(Spacing.xxs)
                        ) {
                            Text(
                                text = account.bankName,
                                style = MaterialTheme.typography.titleSmall
                            )
                            // Mobile-money wallets have no account number.
                            if (account.accountLast4 != AccountBalanceEntity.WALLET_ACCOUNT_MARKER) {
                                Text(
                                    text = "****${account.accountLast4}",
                                    style = PennyWiseText.amountSmall,
                                    color = mutedColor
                                )
                            }
                        }
                        Text(
                            text = CurrencyFormatter.formatCurrency(account.balance, account.currency),
                            style = PennyWiseText.amountRow
                        )
                        if (isSelected) {
                            Spacer(modifier = Modifier.width(Spacing.sm))
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = stringResource(R.string.onboarding_selected_cd),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(Dimensions.Icon.inline)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepIndicator(
    currentStep: OnBoardingStep,
    steps: List<OnBoardingStep>,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        steps.forEachIndexed { index, step ->
            val isActive = step == currentStep
            val isPast = index < steps.indexOf(currentStep)
            Box(
                modifier = Modifier
                    .padding(horizontal = Spacing.xs)
                    .size(if (isActive) STEP_DOT_ACTIVE else STEP_DOT_INACTIVE)
                    .clip(CircleShape)
                    .background(
                        when {
                            isActive -> MaterialTheme.colorScheme.primary
                            isPast -> MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                            else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)
                        }
                    )
            )
        }
    }
}

@Composable
private fun OnBoardingBottomBar(
    uiState: OnBoardingUiState,
    onBack: () -> Unit,
    onNext: () -> Unit,
    onSkip: () -> Unit,
    onStartScan: () -> Unit
) {
    val isFirstStep = uiState.currentStep == OnBoardingStep.WELCOME
    val canGoBack = !isFirstStep && !uiState.isScanning

    // Keep the controls above the system navigation bar under edge-to-edge (#563):
    // the Scaffold's bottomBar slot doesn't apply navigation-bar insets on its own,
    // so without this the gesture/3-button nav bar overlaps the Next button.
    Column(modifier = Modifier.navigationBarsPadding()) {
        StepIndicator(
            currentStep = uiState.currentStep,
            steps = uiState.visibleSteps,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = Spacing.sm)
        )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Back button
        if (canGoBack) {
            IconButton(onClick = onBack, shapes = IconButtonDefaults.shapes()) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.onboarding_back)
                )
            }
        } else {
            Spacer(modifier = Modifier.width(48.dp))
        }

        // Skip / CTA button area
        Row(
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when (uiState.currentStep) {
                OnBoardingStep.WELCOME -> {
                    Button(onClick = onNext, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.onboarding_get_started))
                    }
                }

                OnBoardingStep.PERMISSIONS -> {
                    if (!uiState.hasAnyTrackingEnabled) {
                        TextButton(onClick = onSkip, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.onboarding_skip))
                        }
                    }
                    if (uiState.hasAnyTrackingEnabled) {
                        Button(onClick = onNext, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.onboarding_continue))
                        }
                    }
                }

                OnBoardingStep.SMS_SCAN -> {
                    if (!uiState.isScanning && !uiState.scanCompleted) {
                        TextButton(onClick = onSkip, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.onboarding_skip))
                        }
                        Button(onClick = onStartScan, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.onboarding_start_scanning))
                        }
                    } else if (uiState.isScanning) {
                        TextButton(onClick = onSkip, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.onboarding_skip))
                        }
                    } else if (uiState.scanCompleted) {
                        Button(onClick = onNext, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.onboarding_continue))
                        }
                    }
                }

                OnBoardingStep.ACCOUNT_SETUP -> {
                    if (uiState.selectedAccountKey == null) {
                        TextButton(onClick = onSkip, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.onboarding_skip))
                        }
                    }
                    Button(
                        onClick = onNext,
                        enabled = uiState.selectedAccountKey != null,
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.onboarding_continue))
                    }
                }

                OnBoardingStep.HOME_CUSTOMIZATION -> {
                    Button(
                        onClick = onNext,
                        enabled = !uiState.isCompleting,
                        shapes = ButtonDefaults.shapes()
                    ) {
                        if (uiState.isCompleting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(Dimensions.Icon.medium),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text(stringResource(R.string.onboarding_finish))
                        }
                    }
                }
            }
        }
    }
    }
}

/** Last onboarding step: lets new users tailor Home sections before landing on Home. */
@Composable
private fun HomeCustomizationStep(
    layout: List<Pair<HomeSection, Boolean>>,
    onMoveSection: (HomeSection, Int) -> Unit,
    onSetSectionVisible: (HomeSection, Boolean) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .overScrollVertical()
            .verticalScroll(rememberScrollState())
            .padding(Spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(Spacing.md))

        Icon(
            imageVector = Icons.Filled.Tune,
            contentDescription = null,
            modifier = Modifier.size(HERO_ICON_SIZE_SMALL),
            tint = MaterialTheme.colorScheme.primary
        )

        Spacer(modifier = Modifier.height(Spacing.md))

        Text(
            text = stringResource(R.string.onboarding_home_title),
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(Spacing.sm))

        Text(
            text = stringResource(R.string.onboarding_home_body),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(Spacing.md))

        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer
            ),
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = stringResource(R.string.onboarding_home_menu_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(Spacing.md)
            )
        }

        Spacer(modifier = Modifier.height(Spacing.md))

        HomeSectionListEditor(
            layout = layout,
            onMoveSection = onMoveSection,
            onSetSectionVisible = onSetSectionVisible
        )
    }
}

/** "₹ INR · Indian Rupee" — the localized name helps pick among similar codes. */
private fun currencyLabel(code: String): String {
    val name = runCatching { Currency.getInstance(code).displayName }.getOrNull()
    val symbol = CurrencyFormatter.getCurrencySymbol(code)
    val base = if (symbol == code) code else "$symbol $code"
    return if (name == null || name == code) base else "$base · $name"
}

// Onboarding-only geometry. These are intentionally larger than any in-app
// token: full-screen illustrative moments, not list chrome.
private val HERO_ICON_SIZE = 100.dp
private const val BANK_REQUEST_URL =
    "${com.pennywiseai.tracker.core.Constants.Links.GITHUB_URL}/issues/new?template=bank_support_request.md"
private val PSEUDO_REGIONS = setOf("XA", "XB")
private val HERO_ICON_SIZE_SMALL = 80.dp
private val OPTION_TILE_SIZE = 72.dp
private val SELECTION_RING_WIDTH = 3.dp
private val STEP_DOT_ACTIVE = Spacing.sm
private val STEP_DOT_INACTIVE = 6.dp

package com.pennywiseai.tracker.presentation.add

import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.pennywiseai.shared.domain.money.MinorUnits
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.rules.MerchantSuggestion
import com.pennywiseai.tracker.data.database.rules.MerchantSuggestions
import com.pennywiseai.tracker.data.model.VoiceEntry
import com.pennywiseai.tracker.domain.model.AmountInput
import com.pennywiseai.tracker.ui.components.CategoryChip
import com.pennywiseai.tracker.ui.components.ConnectedChoiceRow
import com.pennywiseai.tracker.ui.components.QuickCategoryPickerSheet
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.amountSumHint
import com.pennywiseai.tracker.ui.components.discardChangesGuard
import com.pennywiseai.tracker.ui.components.normalizeAmount
import com.pennywiseai.tracker.ui.components.rememberAmountInputTransformation
import com.pennywiseai.tracker.ui.icons.CategoryMapping
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.money
import com.pennywiseai.tracker.ui.voice.VoiceInput
import com.pennywiseai.tracker.ui.voice.VoiceMicButton
import com.pennywiseai.tracker.ui.voice.VoiceStatusBar
import com.pennywiseai.tracker.ui.voice.rememberVoiceInput
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * The quick add: an expense or income in a few taps. Amount (and its currency), a
 * category, an optional "where", and a one-line account/date summary that opens on
 * demand. The in-app "+" shows it over the tabs; [QuickAddActivity] shows it for the
 * widgets and the evening recap.
 *
 * Save waits for the row: only a confirmed insert closes the sheet ([onSaved]); a
 * refused or failed one keeps the draft open with the reason. Transfer, Subscription
 * and More details hand the draft to the full form instead.
 *
 * [listenFirst] (a mic opened it) starts listening: one spend or income said fills the
 * sheet; a question goes to [onAsk].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickAddSheet(
    listenFirst: Boolean,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
    onMoreDetails: (QuickAddDraft) -> Unit,
    onAsk: (String) -> Unit,
    onSubscription: ((QuickAddDraft) -> Unit)? = null,
    viewModel: QuickAddViewModel = hiltViewModel()
) {
    var setup by remember { mutableStateOf<QuickAddViewModel.Setup?>(null) }
    LaunchedEffect(Unit) { setup = viewModel.loadSetup() }
    val s = setup ?: return
    // Saveable: a rotation after the words were read shows the sheet, not the mic again.
    var listening by rememberSaveable { mutableStateOf(listenFirst) }
    // Only read as the sheet first fills; its own saveable fields carry it from there.
    var heard by remember { mutableStateOf<VoiceEntry?>(null) }
    // Back, a scrim tap or a swipe down all ask the sheet state first: ask before dropping what's typed.
    val typed = rememberSaveable { mutableStateOf(false) }
    val close by rememberUpdatedState(discardChangesGuard(typed.value, onDismiss))
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)) { value ->
        if (value == SheetValue.Hidden && typed.value) { close(); false } else true
    }
    val scope = rememberCoroutineScope()
    // Keeps the typed draft while the mic pane is up; a voice entry starts it afresh.
    val panes = rememberSaveableStateHolder()
    ModalBottomSheet(onDismissRequest = { close() }, sheetState = sheetState) {
        if (listening) {
            VoicePane(
                setup = s,
                onEntry = {
                    if (it.type == TransactionType.TRANSFER) {
                        // This sheet records a spend or income; a transfer needs the full form's two accounts (#1539).
                        val from = VoiceEntry.transferSource(it.merchant, QuickAddActivity.accounts(s.balances, it.currency, s.profileId), { a -> a.isCreditCard }) { a -> a.bankName }
                        onMoreDetails(
                            QuickAddDraft(
                                amount = it.amount.stripTrailingZeros().toPlainString(),
                                merchant = "",
                                category = null,
                                type = TransactionType.TRANSFER,
                                currency = it.currency,
                                account = from,
                                day = it.date.takeIf { d -> d != LocalDate.now() },
                                toAccount = QuickAddActivity.transferTarget(it.merchant, s.balances, it.currency, s.profileId, from)
                            )
                        )
                    } else {
                        heard = it
                        panes.removeState(FORM_PANE)
                        listening = false
                    }
                },
                onAsk = onAsk,
                onType = { listening = false }
            )
        } else {
            panes.SaveableStateProvider(FORM_PANE) {
                QuickAddForm(
                    setup = s,
                    heard = heard,
                    viewModel = viewModel,
                    onListen = { listening = true },
                    onTypedChange = { typed.value = it },
                    onSaved = {
                        typed.value = false
                        scope.launch { sheetState.hide() }.invokeOnCompletion { onSaved() }
                    },
                    onMoreDetails = onMoreDetails,
                    onSubscription = onSubscription
                )
            }
        }
    }
}

/** Listening: the words as they're heard, then routed once when the user stops talking. */
@Composable
private fun VoicePane(
    setup: QuickAddViewModel.Setup,
    onEntry: (VoiceEntry) -> Unit,
    onAsk: (String) -> Unit,
    onType: () -> Unit
) {
    val context = LocalContext.current
    var transcript by rememberSaveable { mutableStateOf("") }
    var unclear by rememberSaveable { mutableStateOf(false) }
    // A question, with the Chat tab hidden: not the user's mistake, so a different line.
    var chatHidden by rememberSaveable { mutableStateOf(false) }
    // Starts by itself once; a rotation doesn't start it again.
    var started by rememberSaveable { mutableStateOf(false) }
    // Words from a recording still going: only these are routed after a rotation, not
    // ones already routed or left by a recording that failed.
    var midRecording by rememberSaveable { mutableStateOf(false) }
    val categories = setup.expenseCategories + setup.incomeCategories
    fun route(text: String) {
        midRecording = false
        when (
            val route = QuickAddActivity.voiceRoute(text, categories, setup.baseCurrency, setup.chatOpen, setup.modelReady, banks = setup.balances.map { it.bankName }) {
                CategoryMapping.label(context, it)
            }
        ) {
            is QuickAddActivity.VoiceRoute.Fill -> onEntry(route.entry)
            QuickAddActivity.VoiceRoute.Chat -> onAsk(text)
            QuickAddActivity.VoiceRoute.Unclear -> unclear = true
            QuickAddActivity.VoiceRoute.ChatHidden -> chatHidden = true
        }
    }
    val voice = rememberVoiceInput(
        onText = {
            transcript = it
            unclear = false
            chatHidden = false
            midRecording = true
        },
        onDone = ::route
    )
    LaunchedEffect(voice) {
        snapshotFlow { voice.note }.collect { if (it?.isError == true) midRecording = false }
    }
    LaunchedEffect(Unit) {
        // A widget drawn before the phone lost its recognizer: type instead.
        if (!voice.available) return@LaunchedEffect onType()
        // A rotation stopped the mic mid-sentence: use the words it kept, as if the user stopped.
        if (started && midRecording && transcript.isNotEmpty()) return@LaunchedEffect route(transcript)
        if (!started) {
            // Until the recognizer says which languages it has, Arabic on Google's (online
            // only) would start on-device and fail, or skip the consent question.
            val ready = withTimeoutOrNull(LANGUAGES_WAIT_MS) { snapshotFlow { voice.ready }.first { it } } != null
            started = true
            // Still unanswered: leave the mic for the user to tap rather than guess the recognizer.
            if (ready && !voice.active) voice.toggle("")
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.Padding.dialog)
            .padding(bottom = Spacing.lg),
        verticalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.quick_add_voice_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = {
                    voice.cancel()
                    onType()
                },
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.quick_add_voice_type))
            }
        }
        Text(
            text = transcript.ifEmpty { stringResource(R.string.quick_add_voice_hint) },
            // Arabic said reads right to left.
            style = (if (transcript.isEmpty()) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.headlineSmall)
                .copy(textDirection = TextDirection.Content),
            color = if (transcript.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth()
        )
        if (unclear || chatHidden) {
            Text(
                text = stringResource(if (chatHidden) R.string.quick_add_voice_chat_hidden else R.string.quick_add_voice_unclear),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            VoiceStatusBar(voice, Modifier.weight(1f))
            VoiceMicButton(
                voice = voice,
                enabled = true,
                onTap = {
                    unclear = false
                    chatHidden = false
                    // A new recording: the last one's words are done with.
                    if (!voice.active) midRecording = false
                    voice.toggle("")
                }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
private fun QuickAddForm(
    setup: QuickAddViewModel.Setup,
    heard: VoiceEntry?,
    viewModel: QuickAddViewModel,
    onListen: () -> Unit,
    onTypedChange: (Boolean) -> Unit,
    onSaved: () -> Unit,
    onMoreDetails: (QuickAddDraft) -> Unit,
    onSubscription: ((QuickAddDraft) -> Unit)?
) {
    val context = LocalContext.current
    // Saveable: a rotation, the dark theme or a font size change recreates the sheet.
    val amountState = rememberTextFieldState(heard?.amount?.stripTrailingZeros()?.toPlainString().orEmpty())
    val whereState = rememberTextFieldState(heard?.merchant.orEmpty())
    var category by rememberSaveable { mutableStateOf(heard?.category) }
    var income by rememberSaveable { mutableStateOf(heard?.type == TransactionType.INCOME) }
    var currency by rememberSaveable { mutableStateOf(heard?.currency ?: setup.baseCurrency) }
    // A day said out loud ("yesterday") or picked; null is now.
    var day by rememberSaveable { mutableStateOf(heard?.date?.takeIf { it != LocalDate.now() }) }
    // In the entry's currency: a balance moves by the raw amount. Cash is the default; a bank account only when picked.
    val accounts = remember(currency) { QuickAddActivity.accounts(setup.balances, currency, setup.profileId) }
    var accountKey by rememberSaveable { mutableStateOf(QuickAddActivity.defaultAccount(accounts)?.let(QuickAddActivity::keyOf)) }
    val account = accounts.firstOrNull { QuickAddActivity.keyOf(it) == accountKey }
    // The category the words (or the full picker) chose leads the row, so the pick is in view.
    var pinned by rememberSaveable { mutableStateOf(heard?.category) }
    val ofType = if (income) setup.incomeCategories else setup.expenseCategories
    val categories = remember(income, pinned) { ofType.sortedBy { it.name != pinned } }
    val type = if (income) TransactionType.INCOME else TransactionType.EXPENSE
    var showPicker by rememberSaveable { mutableStateOf(false) }
    var showDate by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }
    val gate = remember { SaveGate() }
    val scope = rememberCoroutineScope()
    // The field takes a sum too ("120+35"), typed with the pad's operators.
    val amount = AmountInput.value(amountState.text.toString(), MinorUnits.digits(currency))?.takeIf { it.signum() > 0 }
    var amountFocused by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val resources = LocalResources.current
    // Past merchants for what's typed in "where" (#1392); none once one is picked, until typing resumes.
    var merchantSuggestions by remember { mutableStateOf(emptyList<MerchantSuggestion>()) }
    var pickedMerchant by remember { mutableStateOf<String?>(null) }
    // The category the app filled (learned or from a rule): a rule may replace it, never one the user picked.
    var filledCategory by rememberSaveable { mutableStateOf<String?>(null) }
    // Rules fill the category as in the full Add form (#1686), once there is an amount and a "where".
    LaunchedEffect(Unit) {
        snapshotFlow { Triple(whereState.text.toString(), amountState.text.toString(), listOf(income, currency, accountKey, day)) }
            .collectLatest { (where, amountText) ->
                val typed = AmountInput.value(amountText, MinorUnits.digits(currency))?.takeIf { it.signum() > 0 }
                if (where.isBlank() || typed == null || (category != null && category != filledCategory)) return@collectLatest
                delay(MerchantSuggestions.DEBOUNCE_MS)
                // Read here, not captured: this effect outlives the composition it started in.
                val typeNow = if (income) TransactionType.INCOME else TransactionType.EXPENSE
                val accountNow = QuickAddActivity.accounts(setup.balances, currency, setup.profileId)
                    .firstOrNull { QuickAddActivity.keyOf(it) == accountKey }
                val ruled = viewModel.ruledCategory(QuickAddDraft(amountText, where, category, typeNow, currency, accountNow, day), typed)
                val ofTypeNow = if (income) setup.incomeCategories else setup.expenseCategories
                // Still unpicked (collectLatest drops a stale lookup), and a category of the type in view.
                if (ruled != null && (category == null || category == filledCategory) && ofTypeNow.any { it.name == ruled }) {
                    category = ruled
                    pinned = ruled
                    filledCategory = ruled
                }
            }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { !saving && (amountState.text.isNotBlank() || whereState.text.isNotBlank()) }.collect { onTypedChange(it) }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { whereState.text.toString() }.collectLatest { typed ->
            if (typed.isBlank() || typed == pickedMerchant) {
                merchantSuggestions = emptyList()
                return@collectLatest
            }
            delay(MerchantSuggestions.DEBOUNCE_MS)
            merchantSuggestions = viewModel.suggestMerchants(typed, setup.profileId)
        }
    }

    /** Fills "where", and the category learned for that merchant when none is picked yet. */
    fun pickMerchant(suggestion: MerchantSuggestion) {
        val name = suggestion.merchantName
        pickedMerchant = name
        whereState.setTextAndPlaceCursorAtEnd(name)
        if (category != null) return
        scope.launch {
            val mapped = viewModel.categoryFor(name) ?: return@launch
            val ofTypeNow = if (income) setup.incomeCategories else setup.expenseCategories
            // Still unpicked, still this merchant, and a category of the type in view (one of the other type is left).
            if (category == null && whereState.text.toString() == name && ofTypeNow.any { it.name == mapped }) {
                category = mapped
                pinned = mapped
                filledCategory = mapped
            }
        }
    }

    // A bank message may have recorded this payment already: say so before it's saved twice (#1539).
    var recorded by remember { mutableStateOf<TransactionEntity?>(null) }
    LaunchedEffect(amount, currency, income, day) {
        recorded = null
        delay(MerchantSuggestions.DEBOUNCE_MS)
        recorded = amount?.let { viewModel.recordedFromMessage(it, currency, type, day ?: LocalDate.now()) }
    }

    // Picking a category answers the "category is required" line.
    LaunchedEffect(category) { if (category != null && error == R.string.add_error_category_required) error = null }

    // Filled by voice: what's left is a tap on a category, not typing.
    LaunchedEffect(Unit) { if (heard == null || amountState.text.isEmpty()) focus.requestFocus() }

    /** A finished sum becomes its result, so what's saved or handed on is what the field shows. */
    fun foldAmount() {
        AmountInput.fold(amountState.text.toString(), MinorUnits.digits(currency))?.let {
            amountState.setTextAndPlaceCursorAtEnd(it)
        }
    }

    fun draft(t: TransactionType = type): QuickAddDraft {
        foldAmount()
        return QuickAddDraft(amountState.text.toString(), whereState.text.toString(), category, t, currency, account, day)
    }

    fun save() {
        val a = amount ?: return
        // Save stays tappable without a category, so the tap can say what's missing.
        val c = category ?: run {
            error = R.string.add_error_category_required
            return
        }
        val d = draft()
        scope.launch {
            saving = true
            error = null
            // A save the user started finishes even if the sheet closes meanwhile.
            when (val outcome = gate.save { withContext(NonCancellable) { viewModel.insert(d, a, c) } }) {
                SaveOutcome.Saved -> {
                    viewModel.afterSave()
                    Toast.makeText(
                        context,
                        resources.getString(R.string.quick_add_saved, CurrencyFormatter.formatCurrency(a, d.currency), CategoryMapping.label(context, c)),
                        Toast.LENGTH_SHORT
                    ).show()
                    onSaved()
                }
                SaveOutcome.Busy -> Unit
                SaveOutcome.Refused -> {
                    error = R.string.add_error_duplicate
                    saving = false
                }
                is SaveOutcome.Failed -> {
                    Log.e("QuickAddSheet", "Quick add failed", outcome.error)
                    error = R.string.add_error_save_transaction
                    saving = false
                }
            }
        }
    }

    // The pad sits under the form, and makes way for the "where" keyboard: the sheet's
    // window is resized above a keyboard, so the pad can't stay put underneath it.
    Column(modifier = Modifier.fillMaxWidth().imePadding()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                // Short phones and landscape: scroll rather than run off the sheet.
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Dimensions.Padding.dialog)
                .padding(bottom = Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.add_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )
                // Only where the phone has a recognizer; otherwise the mic would bounce straight back.
                if (remember { VoiceInput.isAvailable(context) }) {
                    IconButton(onClick = onListen, enabled = !saving, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Rounded.Mic, contentDescription = stringResource(R.string.quick_add_voice_title))
                    }
                }
            }
            ConnectedChoiceRow(
                options = listOf(false, true),
                selected = income,
                onSelect = { isIncome ->
                    if (income != isIncome) {
                        income = isIncome
                        // Categories are per type.
                        category = null
                    }
                },
                label = { stringResource(if (it) R.string.txn_type_income else R.string.txn_type_expense) }
            )
            val sumHint = amountSumHint(amountState.text.toString(), currency)
            // The pad types the amount: the phone's keyboard never opens for it, while the cursor,
            // paste and a hardware keyboard still work.
            InterceptPlatformTextInput(interceptor = { _, _ -> awaitCancellation() }) {
                OutlinedTextField(
                    state = amountState,
                    inputTransformation = rememberAmountInputTransformation(currency),
                    label = { Text(stringResource(R.string.add_field_amount)) },
                    leadingIcon = {
                        CurrencyButton(currency, onPick = { picked ->
                            if (picked != currency) {
                                currency = picked
                                // The accounts are per currency: start from the new one's default.
                                accountKey = QuickAddActivity.defaultAccount(QuickAddActivity.accounts(setup.balances, picked, setup.profileId))
                                    ?.let(QuickAddActivity::keyOf)
                            }
                        })
                    },
                    textStyle = MaterialTheme.typography.headlineSmall.money(),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
                    supportingText = sumHint?.let { hint -> { Text(hint.text) } },
                    isError = sumHint?.isError == true,
                    shape = RoundedField.shape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focus)
                        .onFocusChanged { state ->
                            // Leaving the field finishes the sum.
                            if (amountFocused && !state.isFocused) foldAmount()
                            // From "where": its keyboard would stay up over the pad.
                            if (!amountFocused && state.isFocused) keyboard?.hide()
                            amountFocused = state.isFocused
                        }
                )
            }
            // One scrolling row, most-used first, after the full searchable list: the usual
            // pick is in view, right under the amount.
            Row(
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                AssistChip(
                    onClick = {
                        focusManager.clearFocus()
                        showPicker = true
                    },
                    label = { Text(stringResource(R.string.quick_add_all_categories)) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.List, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) }
                )
                categories.forEach { c ->
                    FilterChip(
                        selected = category == c.name,
                        shapes = FilterChipDefaults.shapes(),
                        colors = FilterChipDefaults.filterChipColors(),
                        onClick = {
                            category = c.name
                            filledCategory = null
                            // Typing is done once the category is picked: the sum folds, and a "where" keyboard goes off the pad.
                            focusManager.clearFocus()
                        },
                        label = { Text(categoryLabel(c.name)) },
                        leadingIcon = { CategoryChip(category = c, showText = false) }
                    )
                }
            }
            OutlinedTextField(
                state = whereState,
                placeholder = { Text(stringResource(R.string.quick_add_where_hint)) },
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                shape = RoundedField.shape,
                modifier = Modifier.fillMaxWidth()
            )
            MerchantSuggestionRow(merchantSuggestions, onPick = ::pickMerchant)
            // Account and date: a scrolling row each, always in view. Behind a tap, the account went unseen.
            if (accounts.isNotEmpty()) {
                ChoiceRow(Icons.Rounded.AccountBalance, stringResource(R.string.add_field_account)) {
                    (listOf(null) + accounts).forEach { a ->
                        FilterChip(
                            selected = account?.let(QuickAddActivity::keyOf) == a?.let(QuickAddActivity::keyOf),
                            shapes = FilterChipDefaults.shapes(),
                            colors = FilterChipDefaults.filterChipColors(),
                            onClick = { accountKey = a?.let(QuickAddActivity::keyOf) },
                            label = { Text(a?.displayLabel ?: stringResource(R.string.subscriptions_edit_no_account)) }
                        )
                    }
                }
            }
            ChoiceRow(Icons.Rounded.CalendarToday, stringResource(R.string.add_field_date)) {
                val yesterday = LocalDate.now().minusDays(1)
                FilterChip(
                    selected = day == null,
                    shapes = FilterChipDefaults.shapes(),
                    colors = FilterChipDefaults.filterChipColors(),
                    onClick = { day = null },
                    label = { Text(stringResource(R.string.quick_add_today)) }
                )
                FilterChip(
                    selected = day == yesterday,
                    shapes = FilterChipDefaults.shapes(),
                    colors = FilterChipDefaults.filterChipColors(),
                    onClick = { day = yesterday },
                    label = { Text(stringResource(R.string.quick_add_yesterday)) }
                )
                val other = day?.takeIf { it != yesterday }
                FilterChip(
                    selected = other != null,
                    shapes = FilterChipDefaults.shapes(),
                    colors = FilterChipDefaults.filterChipColors(),
                    onClick = { showDate = true },
                    label = { Text(other?.format(AppDates.dateFormatter()) ?: stringResource(R.string.quick_add_other_date)) }
                )
            }
            // The full form, with what's typed here: as a transfer, a subscription, or with every field.
            FlowRow(verticalArrangement = Arrangement.Center) {
                TextButton(
                    onClick = { onMoreDetails(draft(TransactionType.TRANSFER)) },
                    enabled = !saving,
                    shapes = ButtonDefaults.shapes()
                ) { Text(stringResource(R.string.txn_type_transfer)) }
                onSubscription?.let { open ->
                    TextButton(onClick = { open(draft()) }, enabled = !saving, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.add_tab_subscription))
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { onMoreDetails(draft()) }, enabled = !saving, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.quick_add_more_details))
                }
            }
        }
        recorded?.let { AlreadyRecordedNote(it, Modifier.padding(horizontal = Dimensions.Padding.dialog, vertical = Spacing.sm)) }
        error?.let {
            Text(
                text = stringResource(it),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .padding(horizontal = Dimensions.Padding.dialog)
                    .padding(bottom = Spacing.sm)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        // The keyboard takes the pad's place, and its Save key with it.
        if (WindowInsets.isImeVisible) {
            Button(
                onClick = ::save,
                enabled = amount != null && !saving,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Dimensions.Padding.dialog, vertical = Spacing.sm)
                    .heightIn(min = Dimensions.Component.minTouchTarget)
            ) {
                if (saving) CircularProgressIndicator(Modifier.size(Dimensions.Icon.small)) else Text(stringResource(R.string.add_save))
            }
        }
        // A calculator's layout, left to right in every language.
        if (!WindowInsets.isImeVisible) CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            val labels = mapOf(
                '+' to stringResource(R.string.calculator_plus),
                '−' to stringResource(R.string.calculator_minus),
                '×' to stringResource(R.string.calculator_multiply)
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Dimensions.Padding.dialog)
                    .padding(bottom = Spacing.md)
            ) {
                PAD_ROWS.forEachIndexed { row, keys ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        keys.forEach { key ->
                            FilledTonalIconButton(
                                onClick = {
                                    padPress(amountState.text.toString(), key, MinorUnits.digits(currency))
                                        ?.let { amountState.setTextAndPlaceCursorAtEnd(it) }
                                },
                                enabled = !saving && (key != '.' || MinorUnits.digits(currency) > 0),
                                shapes = IconButtonDefaults.shapes(),
                                modifier = Modifier.weight(1f).heightIn(min = Dimensions.Component.minTouchTarget)
                            ) {
                                if (key == PAD_BACKSPACE) {
                                    Icon(Icons.AutoMirrored.Rounded.Backspace, contentDescription = stringResource(R.string.quick_add_pad_delete))
                                } else {
                                    val label = labels[key]
                                    Text(
                                        text = key.toString(),
                                        style = MaterialTheme.typography.titleLarge,
                                        // "Minus", not "−", for TalkBack.
                                        modifier = if (label != null) Modifier.clearAndSetSemantics { contentDescription = label } else Modifier
                                    )
                                }
                            }
                        }
                        if (row == PAD_ROWS.lastIndex) {
                            FilledIconButton(
                                onClick = ::save,
                                enabled = amount != null && !saving,
                                shapes = IconButtonDefaults.shapes(),
                                modifier = Modifier.weight(1f).heightIn(min = Dimensions.Component.minTouchTarget)
                            ) {
                                if (saving) {
                                    LoadingIndicator(modifier = Modifier.size(Dimensions.Icon.medium))
                                } else {
                                    Icon(Icons.Rounded.Check, contentDescription = stringResource(R.string.add_save))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showPicker) {
        QuickCategoryPickerSheet(
            currentCategory = category.orEmpty(),
            categories = ofType,
            onCategorySelected = {
                category = it
                pinned = it
                filledCategory = null
                showPicker = false
            },
            onDismiss = { showPicker = false },
            mostUsed = setup.mostUsed
        )
    }
    if (showDate) {
        AddDatePickerDialog(
            initial = day ?: LocalDate.now(),
            onPick = { millis ->
                // The picker's millis are UTC midnight of the chosen day.
                val picked = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                day = picked.takeIf { it != LocalDate.now() }
            },
            onDismiss = { showDate = false }
        )
    }
}

/** How long the mic waits for the language list before starting anyway. */
private const val LANGUAGES_WAIT_MS = 3_000L

private const val FORM_PANE = "form"

internal const val PAD_BACKSPACE = '⌫'

/** The number pad's keys, row by row; Save ends the last row. */
private val PAD_ROWS = listOf("123$PAD_BACKSPACE", "456+", "789−", ".0×")

/**
 * The amount after a pad [key] (a digit, '.', an operator or [PAD_BACKSPACE]), typed at the
 * end; null where the field would turn the keystroke away (a third decimal in INR).
 */
internal fun padPress(text: String, key: Char, fractionDigits: Int): String? = when (key) {
    PAD_BACKSPACE -> text.dropLast(1)
    in AmountInput.OPERATORS -> AmountInput.append(text, key)
    else -> normalizeAmount(text + key, fractionDigits, decimalComma = false, before = text)
}

/** A leading icon naming the choice (for TalkBack too), then its chips in one scrolling row. */
@Composable
private fun ChoiceRow(icon: ImageVector, description: String, chips: @Composable RowScope.() -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Icon(icon, contentDescription = description, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            content = chips
        )
    }
}

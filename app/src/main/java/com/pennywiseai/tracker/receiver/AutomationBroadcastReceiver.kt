package com.pennywiseai.tracker.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionLocationRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.domain.usecase.AddTransactionUseCase
import com.pennywiseai.tracker.domain.usecase.DeleteTransactionUseCase
import com.pennywiseai.tracker.ui.components.forTransactionType
import com.pennywiseai.tracker.utils.LocationUtils
import com.pennywiseai.tracker.widget.WidgetRefresher
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

data class AutomationResult(
    val success: Boolean,
    val action: String,
    val affectedCount: Int,
    val transactionId: Long? = null,
    val errorMessage: String? = null
)

/**
 * Generic BroadcastReceiver for external automation systems (e.g., automation apps, shell scripts).
 * Supports CREATE, EDIT, and DELETE operations on transactions with strict validation.
 * In Demo Mode, operations bypass DemoDataStore and safely modify real data in the background.
 */
class AutomationBroadcastReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface AutomationEntryPoint {
        fun addTransactionUseCase(): AddTransactionUseCase
        fun deleteTransactionUseCase(): DeleteTransactionUseCase
        fun transactionRepository(): TransactionRepository
        fun accountBalanceRepository(): AccountBalanceRepository
        fun tagRepository(): TagRepository
        fun categoryRepository(): CategoryRepository
        fun userPreferencesRepository(): UserPreferencesRepository
        fun transactionLocationRepository(): TransactionLocationRepository
        fun financialBrainRealtimeEvaluator(): com.pennywiseai.tracker.worker.FinancialBrainRealtimeEvaluator
        fun budgetThresholdAlertEvaluator(): com.pennywiseai.tracker.worker.BudgetThresholdAlertEvaluator
    }

    override fun onReceive(context: Context, intent: Intent) {
        val entryPoint = EntryPointAccessors.fromApplication(
            context.applicationContext,
            AutomationEntryPoint::class.java
        )

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            try {
                val result = processIntent(context, intent, entryPoint)
                if (result.success && result.affectedCount > 0) {
                    WidgetRefresher.refreshTransactionWidgets(context)
                    runCatching { entryPoint.financialBrainRealtimeEvaluator().evaluateAndNotifyIfNeeded() }
                    runCatching { entryPoint.budgetThresholdAlertEvaluator().evaluateAndNotify() }
                }
                sendResponse(context, intent, result)
            } catch (e: Exception) {
                Log.e(TAG, "Error executing automation intent", e)
                sendResponse(
                    context,
                    intent,
                    AutomationResult(
                        success = false,
                        action = resolveActionName(intent),
                        affectedCount = 0,
                        errorMessage = e.message ?: "Unexpected error during automation processing"
                    )
                )
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "AutomationReceiver"

        const val ACTION_TRANSACTION = "com.pennywiseai.tracker.automation.action.TRANSACTION"
        const val ACTION_CREATE = "com.pennywiseai.tracker.automation.action.CREATE"
        const val ACTION_EDIT = "com.pennywiseai.tracker.automation.action.EDIT"
        const val ACTION_DELETE = "com.pennywiseai.tracker.automation.action.DELETE"
        const val ACTION_RESPONSE = "com.pennywiseai.tracker.automation.action.RESPONSE"

        const val EXTRA_TASK = "task"
        const val EXTRA_ACTION = "action"
        const val EXTRA_SUCCESS = "success"
        const val EXTRA_AFFECTED_COUNT = "affected_count"
        const val EXTRA_TRANSACTION_ID = "transaction_id"
        const val EXTRA_ERROR_MESSAGE = "error_message"
        const val EXTRA_RESPONSE_ACTION = "response_action"

        fun resolveActionName(intent: Intent): String {
            return when (intent.action) {
                ACTION_CREATE -> "CREATE"
                ACTION_EDIT -> "EDIT"
                ACTION_DELETE -> "DELETE"
                else -> {
                    val rawTask = intent.getStringExtra(EXTRA_TASK) ?: intent.getStringExtra(EXTRA_ACTION)
                    rawTask?.trim()?.uppercase() ?: "UNKNOWN"
                }
            }
        }

        suspend fun processIntent(
            context: Context?,
            intent: Intent,
            entryPoint: AutomationEntryPoint
        ): AutomationResult {
            // Check if automation integration is enabled in user settings
            val isEnabled = entryPoint.userPreferencesRepository().isAutomationIntegrationEnabled.first()
            val actionName = resolveActionName(intent)
            if (!isEnabled) {
                return AutomationResult(
                    success = false,
                    action = actionName,
                    affectedCount = 0,
                    errorMessage = "External automation integration is disabled in Settings"
                )
            }

            // Verify secret key if configured
            val configuredSecret = entryPoint.userPreferencesRepository().automationSecretKey.first()
            if (configuredSecret.isNotBlank()) {
                val providedSecret = intent.getStringExtra("secret")
                    ?: intent.getStringExtra("api_key")
                    ?: intent.getStringExtra("key")
                if (providedSecret != configuredSecret) {
                    return AutomationResult(
                        success = false,
                        action = actionName,
                        affectedCount = 0,
                        errorMessage = "Invalid or missing automation secret key"
                    )
                }
            }

            return when (actionName) {
                "CREATE" -> handleCreate(intent, entryPoint)
                "EDIT" -> handleEdit(intent, entryPoint)
                "DELETE" -> handleDelete(intent, entryPoint)
                else -> AutomationResult(
                    success = false,
                    action = actionName,
                    affectedCount = 0,
                    errorMessage = "Unsupported automation task '$actionName'. Supported: CREATE, EDIT, DELETE"
                )
            }
        }

        private suspend fun handleCreate(intent: Intent, entryPoint: AutomationEntryPoint): AutomationResult {
            val amount = parseAmount(intent, "amount", "value", "amt")
            if (amount == null || amount <= BigDecimal.ZERO) {
                return AutomationResult(false, "CREATE", 0, errorMessage = "A positive 'amount' is required")
            }

            val typeStr = getStringExtraAny(intent, "type", "transaction_type")
            val type = if (typeStr != null) {
                parseTransactionType(typeStr) ?: return AutomationResult(
                    false, "CREATE", 0, errorMessage = "Invalid transaction type '$typeStr'. Supported: EXPENSE, INCOME, TRANSFER, INVESTMENT, CREDIT"
                )
            } else {
                TransactionType.EXPENSE
            }

            val merchant = getStringExtraAny(intent, "merchant", "merchant_name", "payee", "title")
                ?: if (type == TransactionType.TRANSFER) "Transfer" else null
            if (merchant.isNullOrBlank()) {
                return AutomationResult(false, "CREATE", 0, errorMessage = "'merchant' is required")
            }

            val categoryName = getStringExtraAny(intent, "category", "category_name")
                ?: if (type == TransactionType.TRANSFER) "Others" else null
            if (categoryName.isNullOrBlank()) {
                return AutomationResult(false, "CREATE", 0, errorMessage = "'category' is required")
            }

            val (catValid, catErr) = validateCategory(entryPoint.categoryRepository(), categoryName, type)
            if (!catValid) {
                return AutomationResult(false, "CREATE", 0, errorMessage = catErr)
            }

            val rawTags = getStringExtraAny(intent, "tags", "tag")
            val tags = parseTags(rawTags)
            val (tagsValid, tagsErr) = validateTags(entryPoint.tagRepository(), tags)
            if (!tagsValid) {
                return AutomationResult(false, "CREATE", 0, errorMessage = tagsErr)
            }

            val date = parseDateTime(intent, "date", "date_time", "datetime", "time") ?: LocalDateTime.now()
            val notes = getStringExtraAny(intent, "notes", "description", "note")
            val reference = getStringExtraAny(intent, "reference", "ref", "upi_ref")
            val isRecurring = getBooleanExtraAny(intent, false, "is_recurring", "recurring")
            val excludedFromAnalytics = getBooleanExtraAny(intent, false, "excluded_from_analytics", "exclude_analytics")
            val currency = getStringExtraAny(intent, "currency", "currency_code")
                ?: entryPoint.userPreferencesRepository().baseCurrency.first()

            val createdId = if (type == TransactionType.TRANSFER) {
                val rawFromBank = getStringExtraAny(intent, "from_bank", "bank", "bank_name")
                val rawFromAccount = getStringExtraAny(intent, "from_account", "account", "account_last4", "last4")
                val rawToBank = getStringExtraAny(intent, "to_bank")
                val rawToAccount = getStringExtraAny(intent, "to_account")

                val (fromBank, fromAccount) = resolveAccount(
                    entryPoint.accountBalanceRepository(),
                    rawFromBank,
                    rawFromAccount,
                    currency
                )
                val (toBank, toAccount) = resolveAccount(
                    entryPoint.accountBalanceRepository(),
                    rawToBank,
                    rawToAccount,
                    currency
                )

                if (fromBank.isNullOrBlank() || fromAccount.isNullOrBlank() || toBank.isNullOrBlank() || toAccount.isNullOrBlank()) {
                    val missing = mutableListOf<String>()
                    if (fromBank.isNullOrBlank()) missing.add("from_bank")
                    if (fromAccount.isNullOrBlank()) missing.add("from_account")
                    if (toBank.isNullOrBlank()) missing.add("to_bank")
                    if (toAccount.isNullOrBlank()) missing.add("to_account")
                    return AutomationResult(
                        false, "CREATE", 0, errorMessage = "TRANSFER requires source and destination accounts. Could not resolve: ${missing.joinToString(", ")}"
                    )
                }
                entryPoint.addTransactionUseCase().executeTransfer(
                    amount = amount,
                    date = date,
                    notes = notes,
                    reference = reference,
                    tags = tags,
                    currency = currency,
                    fromBankName = fromBank,
                    fromLast4 = fromAccount,
                    toBankName = toBank,
                    toLast4 = toAccount,
                    bypassDemo = true
                )
            } else {
                val rawBankName = getStringExtraAny(intent, "bank", "bank_name")
                val rawAccountLast4 = getStringExtraAny(intent, "account", "account_number", "account_last4", "last4")
                val (bankName, accountLast4) = resolveAccount(
                    entryPoint.accountBalanceRepository(),
                    rawBankName,
                    rawAccountLast4,
                    currency
                )
                val hasExplicitClassification = tags.any {
                    it.equals("NEEDS", ignoreCase = true) || it.equals("WANTS", ignoreCase = true)
                }
                entryPoint.addTransactionUseCase().execute(
                    amount = amount,
                    merchant = merchant,
                    category = categoryName,
                    type = type,
                    date = date,
                    notes = notes,
                    reference = reference,
                    tags = tags,
                    isRecurring = isRecurring,
                    bankName = bankName,
                    accountLast4 = accountLast4,
                    currency = currency,
                    excludedFromAnalytics = excludedFromAnalytics,
                    bypassDemo = true,
                    isTagReviewed = hasExplicitClassification
                )
            }

            if (createdId == -1L) {
                return AutomationResult(false, "CREATE", 0, errorMessage = "Transaction creation failed or duplicate detected")
            }

            val lat = parseDouble(intent, "latitude", "lat")
            val lng = parseDouble(intent, "longitude", "lng", "long", "lon")
            val accuracy = parseFloat(intent, "accuracy")
            if (lat != null && lng != null && LocationUtils.isValid(lat, lng)) {
                entryPoint.transactionLocationRepository().saveLocation(createdId, lat, lng, accuracy)
            }

            return AutomationResult(
                success = true,
                action = "CREATE",
                affectedCount = 1,
                transactionId = createdId
            )
        }

        private suspend fun handleEdit(intent: Intent, entryPoint: AutomationEntryPoint): AutomationResult {
            val filterId = if (intent.hasExtra("filter_id")) intent.getLongExtra("filter_id", -1L).takeIf { it > 0 }
                else if (intent.hasExtra("id")) intent.getLongExtra("id", -1L).takeIf { it > 0 }
                else getStringExtraAny(intent, "filter_id", "id")?.toLongOrNull()

            val filterMerchant = getStringExtraAny(intent, "filter_merchant", "find_merchant")
            val filterTypeStr = getStringExtraAny(intent, "filter_type", "find_type")
            val filterType = if (filterTypeStr != null) parseTransactionType(filterTypeStr) else null
            val filterCategory = getStringExtraAny(intent, "filter_category", "find_category")
            val filterAmount = parseAmount(intent, "filter_amount", "find_amount")
            val filterDateFrom = parseDateTime(intent, "filter_date_from", "find_date_from", "filter_from", "find_from")
            val filterDateTo = parseDateTime(intent, "filter_date_to", "find_date_to", "filter_to", "find_to")
            val filterBank = getStringExtraAny(intent, "filter_bank", "find_bank")
            val filterAccount = getStringExtraAny(intent, "filter_account", "find_account")
            val filterTag = getStringExtraAny(intent, "filter_tag", "find_tag")
            val filterReference = getStringExtraAny(intent, "filter_reference", "find_reference")

            val hasFilter = filterId != null || filterMerchant != null || filterType != null ||
                filterCategory != null || filterAmount != null || filterDateFrom != null ||
                filterDateTo != null || filterBank != null || filterAccount != null ||
                filterTag != null || filterReference != null

            if (!hasFilter) {
                return AutomationResult(false, "EDIT", 0, errorMessage = "At least one search/filter criterion is required for EDIT")
            }

            val newAmount = parseAmount(intent, "new_amount", "amount")
            if (newAmount != null && newAmount <= BigDecimal.ZERO) {
                return AutomationResult(false, "EDIT", 0, errorMessage = "Updated 'amount' must be positive")
            }
            val newTypeStr = getStringExtraAny(intent, "new_type", "type")
            val newType = if (newTypeStr != null) {
                parseTransactionType(newTypeStr) ?: return AutomationResult(
                    false, "EDIT", 0, errorMessage = "Invalid update type '$newTypeStr'"
                )
            } else null

            val newCategory = getStringExtraAny(intent, "new_category", "category")
            val newMerchant = getStringExtraAny(intent, "new_merchant", "merchant")
            val newDate = parseDateTime(intent, "new_date", "date")
            val newNotes = getStringExtraAny(intent, "new_notes", "notes", "new_description", "description")
            val newReference = getStringExtraAny(intent, "new_reference", "reference")
            val newCurrency = getStringExtraAny(intent, "new_currency", "currency")
            val rawNewBank = getStringExtraAny(intent, "new_bank", "bank")
            val rawNewAccount = getStringExtraAny(intent, "new_account", "account")
            val (resolvedNewBank, resolvedNewAccount) = resolveAccount(
                entryPoint.accountBalanceRepository(),
                rawNewBank,
                rawNewAccount,
                newCurrency
            )
            val newBank = resolvedNewBank ?: rawNewBank
            val newAccount = resolvedNewAccount ?: rawNewAccount
            val newExcludedFromAnalytics = if (intent.hasExtra("excluded_from_analytics") || intent.hasExtra("new_excluded_from_analytics")) {
                getBooleanExtraAny(intent, false, "new_excluded_from_analytics", "excluded_from_analytics")
            } else null

            val newTagsRaw = getStringExtraAny(intent, "new_tags", "tags")
            val newTags = if (newTagsRaw != null) parseTags(newTagsRaw) else null
            if (newTags != null) {
                val (tagsValid, tagsErr) = validateTags(entryPoint.tagRepository(), newTags)
                if (!tagsValid) return AutomationResult(false, "EDIT", 0, errorMessage = tagsErr)
            }

            val addTagsRaw = getStringExtraAny(intent, "add_tags")
            val addTags = if (addTagsRaw != null) parseTags(addTagsRaw) else null
            if (addTags != null) {
                val (tagsValid, tagsErr) = validateTags(entryPoint.tagRepository(), addTags)
                if (!tagsValid) return AutomationResult(false, "EDIT", 0, errorMessage = tagsErr)
            }

            val removeTagsRaw = getStringExtraAny(intent, "remove_tags")
            val removeTags = if (removeTagsRaw != null) parseTags(removeTagsRaw) else null

            val removeLocation = getBooleanExtraAny(intent, false, "remove_location")
            val newLat = parseDouble(intent, "new_latitude", "latitude", "lat")
            val newLng = parseDouble(intent, "new_longitude", "longitude", "lng", "long", "lon")
            val newAccuracy = parseFloat(intent, "new_accuracy", "accuracy")

            val allTx = entryPoint.transactionRepository().getAllTransactionsList(bypassDemo = true)
            val matches = allTx.filter { tx ->
                if (filterId != null && tx.id != filterId) return@filter false
                if (filterMerchant != null && !tx.merchantName.contains(filterMerchant, ignoreCase = true)) return@filter false
                if (filterType != null && tx.transactionType != filterType) return@filter false
                if (filterCategory != null && !tx.category.equals(filterCategory, ignoreCase = true)) return@filter false
                if (filterAmount != null && tx.amount.compareTo(filterAmount) != 0) return@filter false
                if (filterDateFrom != null && tx.dateTime < filterDateFrom) return@filter false
                if (filterDateTo != null && tx.dateTime > filterDateTo) return@filter false
                if (filterBank != null && !(tx.bankName?.contains(filterBank, ignoreCase = true) == true)) return@filter false
                if (filterAccount != null && !(tx.accountNumber?.contains(filterAccount, ignoreCase = true) == true)) return@filter false
                if (filterReference != null && !(tx.reference?.contains(filterReference, ignoreCase = true) == true)) return@filter false
                if (filterTag != null) {
                    val txTags = entryPoint.tagRepository().getTagNamesForTransaction(tx.id, bypassDemo = true)
                    if (txTags.none { it.equals(filterTag, ignoreCase = true) }) return@filter false
                }
                true
            }

            if (matches.isEmpty()) {
                return AutomationResult(true, "EDIT", 0, errorMessage = "No transactions matched the search criteria")
            }

            // Validate category compatibility across all target matches before mutating anything
            for (tx in matches) {
                val targetType = newType ?: tx.transactionType
                if (newCategory != null) {
                    val (catValid, catErr) = validateCategory(entryPoint.categoryRepository(), newCategory, targetType)
                    if (!catValid) return AutomationResult(false, "EDIT", 0, errorMessage = catErr)
                } else if (newType != null) {
                    val (catValid, catErr) = validateCategory(entryPoint.categoryRepository(), tx.category, newType)
                    if (!catValid) {
                        return AutomationResult(
                            false, "EDIT", 0,
                            errorMessage = "Current category '${tx.category}' of transaction #${tx.id} is incompatible with new type $newType. Please specify a compatible 'new_category'."
                        )
                    }
                }
            }

            // Perform updates
            for (tx in matches) {
                val explicitClassificationEdited = (newTags ?: emptyList()).any {
                    it.equals("NEEDS", ignoreCase = true) || it.equals("WANTS", ignoreCase = true)
                } || (addTags ?: emptyList()).any {
                    it.equals("NEEDS", ignoreCase = true) || it.equals("WANTS", ignoreCase = true)
                }
                val updatedTx = tx.copy(
                    amount = newAmount ?: tx.amount,
                    merchantName = newMerchant ?: tx.merchantName,
                    category = newCategory ?: tx.category,
                    transactionType = newType ?: tx.transactionType,
                    dateTime = newDate ?: tx.dateTime,
                    description = newNotes ?: tx.description,
                    reference = newReference ?: tx.reference,
                    bankName = newBank ?: tx.bankName,
                    accountNumber = newAccount ?: tx.accountNumber,
                    currency = newCurrency ?: tx.currency,
                    excludedFromAnalytics = newExcludedFromAnalytics ?: tx.excludedFromAnalytics,
                    isTagReviewed = tx.isTagReviewed || explicitClassificationEdited,
                    updatedAt = LocalDateTime.now()
                )

                if (updatedTx != tx) {
                    entryPoint.accountBalanceRepository().applyTransactionBalanceShift(
                        original = tx,
                        updated = updatedTx,
                        bypassDemo = true
                    )
                    val oldBank = tx.bankName
                    val oldAcct = tx.accountNumber
                    val updBank = updatedTx.bankName
                    val updAcct = updatedTx.accountNumber
                    if (oldBank != null && oldAcct != null) {
                        entryPoint.accountBalanceRepository().recomputeManualBalance(oldBank, oldAcct)
                    }
                    if (updBank != null && updAcct != null && (updBank != oldBank || updAcct != oldAcct)) {
                        entryPoint.accountBalanceRepository().recomputeManualBalance(updBank, updAcct)
                    }
                    entryPoint.transactionRepository().updateTransaction(updatedTx, bypassDemo = true)
                }

                if (newTags != null) {
                    entryPoint.tagRepository().setTagsForTransaction(tx.id, newTags, bypassDemo = true)
                } else if (addTags != null || removeTags != null) {
                    val currentTags = entryPoint.tagRepository().getTagNamesForTransaction(tx.id, bypassDemo = true)
                    val updatedTags = (currentTags + (addTags ?: emptyList()))
                        .filter { tag -> removeTags?.none { it.equals(tag, ignoreCase = true) } != false }
                        .distinct()
                    entryPoint.tagRepository().setTagsForTransaction(tx.id, updatedTags, bypassDemo = true)
                }

                if (tx.smsBody == null) {
                    if (removeLocation) {
                        entryPoint.transactionLocationRepository().deleteLocation(tx.id)
                    } else if (newLat != null && newLng != null && LocationUtils.isValid(newLat, newLng)) {
                        entryPoint.transactionLocationRepository().saveLocation(tx.id, newLat, newLng, newAccuracy)
                    }
                }
            }

            return AutomationResult(
                success = true,
                action = "EDIT",
                affectedCount = matches.size
            )
        }

        private suspend fun handleDelete(intent: Intent, entryPoint: AutomationEntryPoint): AutomationResult {
            val filterId = if (intent.hasExtra("filter_id")) intent.getLongExtra("filter_id", -1L).takeIf { it > 0 }
                else if (intent.hasExtra("id")) intent.getLongExtra("id", -1L).takeIf { it > 0 }
                else getStringExtraAny(intent, "filter_id", "id")?.toLongOrNull()

            val filterMerchant = getStringExtraAny(intent, "filter_merchant", "find_merchant")
            val filterTypeStr = getStringExtraAny(intent, "filter_type", "find_type")
            val filterType = if (filterTypeStr != null) parseTransactionType(filterTypeStr) else null
            val filterCategory = getStringExtraAny(intent, "filter_category", "find_category")
            val filterAmount = parseAmount(intent, "filter_amount", "find_amount")
            val filterDateFrom = parseDateTime(intent, "filter_date_from", "find_date_from", "filter_from", "find_from")
            val filterDateTo = parseDateTime(intent, "filter_date_to", "find_date_to", "filter_to", "find_to")
            val filterBank = getStringExtraAny(intent, "filter_bank", "find_bank")
            val filterAccount = getStringExtraAny(intent, "filter_account", "find_account")
            val filterTag = getStringExtraAny(intent, "filter_tag", "find_tag")
            val filterReference = getStringExtraAny(intent, "filter_reference", "find_reference")

            val hasFilter = filterId != null || filterMerchant != null || filterType != null ||
                filterCategory != null || filterAmount != null || filterDateFrom != null ||
                filterDateTo != null || filterBank != null || filterAccount != null ||
                filterTag != null || filterReference != null

            if (!hasFilter) {
                return AutomationResult(false, "DELETE", 0, errorMessage = "At least one search/filter criterion is required for DELETE")
            }

            val allTx = entryPoint.transactionRepository().getAllTransactionsList(bypassDemo = true)
            val matches = allTx.filter { tx ->
                if (filterId != null && tx.id != filterId) return@filter false
                if (filterMerchant != null && !tx.merchantName.contains(filterMerchant, ignoreCase = true)) return@filter false
                if (filterType != null && tx.transactionType != filterType) return@filter false
                if (filterCategory != null && !tx.category.equals(filterCategory, ignoreCase = true)) return@filter false
                if (filterAmount != null && tx.amount.compareTo(filterAmount) != 0) return@filter false
                if (filterDateFrom != null && tx.dateTime < filterDateFrom) return@filter false
                if (filterDateTo != null && tx.dateTime > filterDateTo) return@filter false
                if (filterBank != null && !(tx.bankName?.contains(filterBank, ignoreCase = true) == true)) return@filter false
                if (filterAccount != null && !(tx.accountNumber?.contains(filterAccount, ignoreCase = true) == true)) return@filter false
                if (filterReference != null && !(tx.reference?.contains(filterReference, ignoreCase = true) == true)) return@filter false
                if (filterTag != null) {
                    val txTags = entryPoint.tagRepository().getTagNamesForTransaction(tx.id, bypassDemo = true)
                    if (txTags.none { it.equals(filterTag, ignoreCase = true) }) return@filter false
                }
                true
            }

            if (matches.isEmpty()) {
                return AutomationResult(true, "DELETE", 0, errorMessage = "No transactions matched the search criteria")
            }

            val hardDelete = getBooleanExtraAny(intent, false, "hard_delete", "hardDelete")
            entryPoint.deleteTransactionUseCase().invoke(matches, hardDelete = hardDelete, bypassDemo = true)

            return AutomationResult(
                success = true,
                action = "DELETE",
                affectedCount = matches.size
            )
        }

        private fun sendResponse(
            context: Context,
            requestIntent: Intent,
            result: AutomationResult
        ) {
            val responseAction = requestIntent.getStringExtra(EXTRA_RESPONSE_ACTION)
                ?.takeIf { it.isNotBlank() }
                ?: ACTION_RESPONSE
            val responseIntent = Intent(responseAction).apply {
                putExtra(EXTRA_SUCCESS, result.success)
                putExtra(EXTRA_ACTION, result.action)
                putExtra(EXTRA_AFFECTED_COUNT, result.affectedCount)
                if (result.transactionId != null) {
                    putExtra(EXTRA_TRANSACTION_ID, result.transactionId)
                }
                if (result.errorMessage != null) {
                    putExtra(EXTRA_ERROR_MESSAGE, result.errorMessage)
                }
            }
            context.sendBroadcast(responseIntent)
        }

        fun parseAmount(intent: Intent, vararg keys: String): BigDecimal? {
            for (key in keys) {
                if (!intent.hasExtra(key)) continue
                val num = intent.getDoubleExtra(key, Double.NaN)
                if (!num.isNaN()) {
                    return BigDecimal.valueOf(num)
                }
                val str = intent.getStringExtra(key)?.trim()
                if (!str.isNullOrEmpty()) {
                    val cleanStr = str.replace(Regex("[^0-9.-]"), "")
                    val parsed = cleanStr.toBigDecimalOrNull()
                    if (parsed != null) return parsed
                }
            }
            return null
        }

        fun parseDateTime(intent: Intent, vararg keys: String): LocalDateTime? {
            for (key in keys) {
                if (!intent.hasExtra(key)) continue
                val millis = intent.getLongExtra(key, -1L)
                if (millis > 0) {
                    return if (millis > 1_000_000_000_000L) {
                        Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDateTime()
                    } else {
                        Instant.ofEpochSecond(millis).atZone(ZoneId.systemDefault()).toLocalDateTime()
                    }
                }
                val str = intent.getStringExtra(key)?.trim()
                if (!str.isNullOrBlank()) {
                    if (str.equals("now", ignoreCase = true) || str.equals("today", ignoreCase = true)) {
                        return LocalDateTime.now()
                    }
                    try {
                        return LocalDateTime.parse(str)
                    } catch (_: DateTimeParseException) {}
                    try {
                        return java.time.OffsetDateTime.parse(str).toLocalDateTime()
                    } catch (_: DateTimeParseException) {}
                    try {
                        return java.time.ZonedDateTime.parse(str).toLocalDateTime()
                    } catch (_: DateTimeParseException) {}

                    val patterns = listOf(
                        "yyyy-MM-dd HH:mm:ss",
                        "yyyy-MM-dd HH:mm",
                        "yyyy/MM/dd HH:mm:ss",
                        "yyyy/MM/dd HH:mm",
                        "dd-MM-yyyy HH:mm:ss",
                        "dd-MM-yyyy HH:mm",
                        "dd/MM/yyyy HH:mm:ss",
                        "dd/MM/yyyy HH:mm"
                    )
                    for (pattern in patterns) {
                        try {
                            return LocalDateTime.parse(str, DateTimeFormatter.ofPattern(pattern))
                        } catch (_: DateTimeParseException) {}
                    }
                    val datePatterns = listOf("yyyy-MM-dd", "yyyy/MM/dd", "dd-MM-yyyy", "dd/MM/yyyy")
                    for (pattern in datePatterns) {
                        try {
                            val date = LocalDate.parse(str, DateTimeFormatter.ofPattern(pattern))
                            return date.atTime(LocalTime.now())
                        } catch (_: DateTimeParseException) {}
                    }
                }
            }
            return null
        }

        fun parseTransactionType(str: String?): TransactionType? {
            if (str == null) return null
            return when (str.trim().uppercase()) {
                "EXPENSE" -> TransactionType.EXPENSE
                "INCOME" -> TransactionType.INCOME
                "TRANSFER" -> TransactionType.TRANSFER
                "INVESTMENT" -> TransactionType.INVESTMENT
                "CREDIT" -> TransactionType.CREDIT
                else -> null
            }
        }

        fun parseTags(str: String?): List<String> {
            if (str.isNullOrBlank()) return emptyList()
            return str.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }

        fun getStringExtraAny(intent: Intent, vararg keys: String): String? {
            for (key in keys) {
                val value = intent.getStringExtra(key)?.trim()
                if (!value.isNullOrBlank()) return value
            }
            return null
        }

        fun getBooleanExtraAny(intent: Intent, default: Boolean = false, vararg keys: String): Boolean {
            for (key in keys) {
                if (!intent.hasExtra(key)) continue
                val str = intent.getStringExtra(key)?.trim()?.lowercase()
                if (str != null) {
                    if (str in setOf("true", "1", "yes", "y")) return true
                    if (str in setOf("false", "0", "no", "n")) return false
                }
                val boolVal = runCatching { intent.getBooleanExtra(key, default) }.getOrNull()
                if (boolVal != null) return boolVal
            }
            return default
        }

        fun parseDouble(intent: Intent, vararg keys: String): Double? {
            for (key in keys) {
                if (intent.hasExtra(key)) {
                    val d = runCatching { intent.getDoubleExtra(key, Double.NaN) }.getOrNull()
                    if (d != null && !d.isNaN()) return d
                    val s = intent.getStringExtra(key)?.trim()?.toDoubleOrNull()
                    if (s != null) return s
                }
            }
            return null
        }

        fun parseFloat(intent: Intent, vararg keys: String): Float? {
            for (key in keys) {
                if (intent.hasExtra(key)) {
                    val f = runCatching { intent.getFloatExtra(key, Float.NaN) }.getOrNull()
                    if (f != null && !f.isNaN()) return f
                    val s = intent.getStringExtra(key)?.trim()?.toFloatOrNull()
                    if (s != null) return s
                }
            }
            return null
        }

        suspend fun resolveAccount(
            accountBalanceRepository: AccountBalanceRepository,
            bankName: String?,
            accountInput: String?,
            currency: String?
        ): Pair<String?, String?> {
            if (bankName.isNullOrBlank() && accountInput.isNullOrBlank()) {
                return null to null
            }
            val isCashBank = bankName?.trim()?.equals("Cash", ignoreCase = true) == true
            val isCashAcct = accountInput?.trim()?.let {
                it.equals("Cash", ignoreCase = true) || it.equals("CASH", ignoreCase = true)
            } == true

            if (isCashBank || isCashAcct) {
                val cashAcc = accountBalanceRepository.ensureDefaultCashAccount(currency ?: "INR")
                return cashAcc.bankName to cashAcc.accountLast4
            }

            val accounts = accountBalanceRepository.getAllLatestBalancesOnce(bypassDemo = true)
            var resolvedBank = bankName?.trim()
            var resolvedAccount = accountInput?.trim()

            if (resolvedBank != null && resolvedAccount.isNullOrBlank()) {
                val matches = accounts.filter { it.bankName.equals(resolvedBank, ignoreCase = true) }
                if (matches.size == 1) {
                    resolvedBank = matches.first().bankName
                    resolvedAccount = matches.first().accountLast4
                }
            } else if (resolvedBank != null && resolvedAccount != null) {
                val match = accounts.firstOrNull {
                    it.bankName.equals(resolvedBank, ignoreCase = true) &&
                        (it.accountLast4.equals(resolvedAccount, ignoreCase = true) ||
                         it.accountLast4.takeLast(4).equals(resolvedAccount.takeLast(4), ignoreCase = true))
                }
                if (match != null) {
                    resolvedBank = match.bankName
                    resolvedAccount = match.accountLast4
                }
            }
            return resolvedBank to resolvedAccount
        }

        suspend fun validateCategory(
            categoryRepository: CategoryRepository,
            categoryName: String,
            targetType: TransactionType
        ): Pair<Boolean, String?> {
            val allCategories = categoryRepository.getAllCategories().first()
            val match = allCategories.find { it.name.equals(categoryName.trim(), ignoreCase = true) }
                ?: return false to "Category '$categoryName' does not exist in ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME}"

            val compatible = allCategories.forTransactionType(targetType)
            if (compatible.none { it.id == match.id }) {
                return false to "Category '${match.name}' is not compatible with transaction type $targetType"
            }
            return true to null
        }

        suspend fun validateTags(
            tagRepository: TagRepository,
            tags: List<String>
        ): Pair<Boolean, String?> {
            if (tags.isEmpty()) return true to null
            val existingTagNames = tagRepository.observeAllTagNames().first().map { it.trim().lowercase() }.toSet()
            for (tag in tags) {
                if (tag.lowercase() !in existingTagNames) {
                    return false to "Tag '$tag' does not exist in ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME}. Please create it in the app first."
                }
            }
            return true to null
        }
    }
}

package com.pennywiseai.tracker.domain.service

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.mapper.withOwnLegOf
import com.pennywiseai.tracker.domain.model.rule.*
import com.pennywiseai.tracker.utils.LocationUtils
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import com.pennywiseai.tracker.utils.toLatinDigits
import java.time.LocalDateTime
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RuleEngine @Inject constructor() {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun evaluateRules(
        transaction: TransactionEntity,
        smsText: String?,
        rules: List<TransactionRule>,
        location: Pair<Double, Double>? = null,
        categoryCompatibilityCheck: ((categoryName: String, type: TransactionType) -> Boolean)? = null
    ): Pair<TransactionEntity, List<RuleApplication>> {
        val sortedRules = rules
            .filter { it.isActive }
            .sortedBy { it.priority }

        var modifiedTransaction = transaction
        var currentLocation = location
        val applications = mutableListOf<RuleApplication>()

        for (rule in sortedRules) {
            if (evaluateConditions(modifiedTransaction, smsText, rule.conditions, currentLocation)) {
                val (newTransaction, updatedLocation, fieldMods) = applyActions(
                    transaction = modifiedTransaction,
                    actions = rule.actions,
                    currentLocation = currentLocation,
                    categoryCompatibilityCheck = categoryCompatibilityCheck
                )

                if (fieldMods.isNotEmpty()) {
                    modifiedTransaction = newTransaction
                    currentLocation = updatedLocation
                    applications.add(
                        RuleApplication(
                            ruleId = rule.id,
                            ruleName = rule.name,
                            transactionId = transaction.id.toString(),
                            fieldsModified = fieldMods,
                            appliedAt = System.currentTimeMillis()
                        )
                    )
                }
            }
        }

        return modifiedTransaction to applications
    }

    /**
     * Evaluates rules for a specific transaction type.
     * This is a convenience method that pre-filters rules based on transaction type.
     */
    fun evaluateRulesForType(
        transaction: TransactionEntity,
        smsText: String?,
        rules: List<TransactionRule>,
        type: TransactionType,
        location: Pair<Double, Double>? = null,
        categoryCompatibilityCheck: ((categoryName: String, type: TransactionType) -> Boolean)? = null
    ): Pair<TransactionEntity, List<RuleApplication>> {
        // Pre-filter rules that apply to this transaction type. This is an optimization
        // for the common AND-only case; the shared helper conservatively passes through
        // rules with OR logic or non-pre-filterable TYPE operators for full evaluation.
        val applicableRules = rules.filter { rule ->
            isRuleApplicableToTransactionType(rule, type)
        }

        return evaluateRules(transaction, smsText, applicableRules, location, categoryCompatibilityCheck)
    }

    /**
     * Checks if a transaction should be blocked based on blocking rules.
     * Returns the first blocking rule that matches, or null if no blocking rules match.
     */
    fun shouldBlockTransaction(
        transaction: TransactionEntity,
        smsText: String?,
        rules: List<TransactionRule>,
        location: Pair<Double, Double>? = null
    ): TransactionRule? {
        // Filter for rules that have a BLOCK action
        val blockingRules = rules
            .filter { it.isActive }
            .filter { rule ->
                rule.actions.any { action -> action.actionType == ActionType.BLOCK }
            }
            .sortedBy { it.priority }

        // Return the first rule that matches the conditions
        for (rule in blockingRules) {
            if (evaluateConditions(transaction, smsText, rule.conditions, location)) {
                return rule
            }
        }

        return null
    }

    private fun evaluateConditions(
        transaction: TransactionEntity,
        smsText: String?,
        conditions: List<RuleCondition>,
        location: Pair<Double, Double>? = null
    ): Boolean {
        if (conditions.isEmpty()) return false

        // Each condition (after the first) carries a logicalOperator describing how it
        // combines with the running result so far. Evaluation is left-to-right with no
        // precedence — "A AND B OR C" reads as "(A AND B) OR C" — which matches the
        // most common user intent of "either these together, or that".
        var result = evaluateCondition(transaction, smsText, conditions.first(), location)
        for (i in 1 until conditions.size) {
            val condition = conditions[i]
            val condResult = evaluateCondition(transaction, smsText, condition, location)
            result = when (condition.logicalOperator) {
                LogicalOperator.AND -> result && condResult
                LogicalOperator.OR -> result || condResult
            }
        }
        return result
    }

    private fun evaluateCondition(
        transaction: TransactionEntity,
        smsText: String?,
        savedCondition: RuleCondition,
        location: Pair<Double, Double>? = null
    ): Boolean {
        // Time fields read in Latin digits (see getFieldValue). A value typed on an
        // Arabic keyboard, or saved while the engine still printed ٠٩, reads ٠-٩;
        // fold it to 0-9 so both match. Text fields are left alone.
        val latin = if (savedCondition.field in TIME_FIELDS) {
            savedCondition.copy(value = savedCondition.value.toLatinDigits())
        } else savedCondition
        // Hour and day numbers compare as numbers: "5" is the 5th although the engine
        // prints "05", and an imported "01" is Monday although it prints "1" (#1818).
        val wholeNumbers = latin.field in WHOLE_NUMBER_FIELDS
        val condition = if (wholeNumbers) latin.copy(value = latin.value.plainInts()) else latin

        if (condition.field == TransactionField.LOCATION && condition.operator == ConditionOperator.WITHIN_RADIUS) {
            val parsedTarget = LocationUtils.parseLocationCondition(condition.value) ?: return false
            val current = location ?: return false
            return LocationUtils.distanceMeters(
                current.first, current.second,
                parsedTarget.first, parsedTarget.second
            ) <= parsedTarget.third
        }

        val fieldValue = getFieldValue(transaction, smsText, condition.field, location)
            .let { if (wholeNumbers) it.plainInts() else it }

        // AMOUNT is compared as a number, not as text. The field value is
        // BigDecimal.toString(), so "100" or "100.0" would never string-match an
        // amount stored as 100.00 — the editor offers "=" for amounts, so those
        // rules simply never fired.
        val amountEquality = condition.field == TransactionField.AMOUNT &&
            condition.value.toBigDecimalOrNull() != null &&
            fieldValue.toBigDecimalOrNull() != null

        return when (condition.operator) {
            ConditionOperator.EQUALS ->
                if (amountEquality) compareNumeric(fieldValue, condition.value) == 0
                else fieldValue.equals(condition.value, ignoreCase = true)
            ConditionOperator.NOT_EQUALS -> {
                if (condition.field == TransactionField.ACCOUNT && fieldValue.isBlank()) false
                else if (amountEquality) compareNumeric(fieldValue, condition.value) != 0
                else !fieldValue.equals(condition.value, ignoreCase = true)
            }
            ConditionOperator.CONTAINS -> fieldValue.contains(condition.value, ignoreCase = true)
            ConditionOperator.NOT_CONTAINS -> !fieldValue.contains(condition.value, ignoreCase = true)
            ConditionOperator.STARTS_WITH -> fieldValue.startsWith(condition.value, ignoreCase = true)
            ConditionOperator.ENDS_WITH -> fieldValue.endsWith(condition.value, ignoreCase = true)
            ConditionOperator.LESS_THAN -> compareNumeric(fieldValue, condition.value) < 0
            ConditionOperator.GREATER_THAN -> compareNumeric(fieldValue, condition.value) > 0
            ConditionOperator.LESS_THAN_OR_EQUAL -> compareNumeric(fieldValue, condition.value) <= 0
            ConditionOperator.GREATER_THAN_OR_EQUAL -> compareNumeric(fieldValue, condition.value) >= 0
            ConditionOperator.IN -> condition.value.split(",").map { it.trim() }
                .any { fieldValue.equals(it, ignoreCase = true) }
            ConditionOperator.NOT_IN -> !condition.value.split(",").map { it.trim() }
                .any { fieldValue.equals(it, ignoreCase = true) }
            ConditionOperator.REGEX_MATCHES -> fieldValue.matches(Regex(condition.value))
            ConditionOperator.IS_EMPTY -> fieldValue.isBlank()
            ConditionOperator.IS_NOT_EMPTY -> fieldValue.isNotBlank()
            ConditionOperator.WITHIN_RADIUS -> false
        }
    }

    /**
     * Returns the string value of a [TransactionField] for a given transaction.
     * For [TransactionField.ACCOUNT] returns `"BankName||Last4"`, or empty if bank/account is null.
     */
    private fun getFieldValue(
        transaction: TransactionEntity,
        smsText: String?,
        field: TransactionField,
        location: Pair<Double, Double>? = null
    ): String {
        return when (field) {
            TransactionField.AMOUNT -> transaction.amount.toString()
            TransactionField.TYPE -> transaction.transactionType.name
            TransactionField.CATEGORY -> transaction.category
            TransactionField.MERCHANT -> transaction.merchantName
            TransactionField.NARRATION -> transaction.description ?: ""
            TransactionField.SMS_TEXT -> smsText ?: transaction.smsBody ?: ""
            TransactionField.SMS_SENDER -> transaction.smsSender ?: ""
            TransactionField.BANK_NAME -> transaction.bankName ?: ""
            TransactionField.TRANSACTION_HOUR ->
                String.format(Locale.ROOT, "%02d", transaction.dateTime.hour)
            TransactionField.TRANSACTION_TIME ->
                String.format(Locale.ROOT, "%02d:%02d", transaction.dateTime.hour, transaction.dateTime.minute)
            TransactionField.TRANSACTION_DAY_OF_WEEK ->
                transaction.dateTime.dayOfWeek.value.toString()
            TransactionField.TRANSACTION_DAY_OF_MONTH ->
                String.format(Locale.ROOT, "%02d", transaction.dateTime.dayOfMonth)
            TransactionField.TRANSACTION_DATE ->
                transaction.dateTime.toLocalDate().toString()
            TransactionField.ACCOUNT -> {
                val bank = transaction.bankName
                val last4 = transaction.accountNumber?.takeLast(4)
                if (bank != null && last4 != null) "$bank||$last4" else ""
            }
            TransactionField.LOCATION ->
                location?.let { LocationUtils.formatCoordinates(it.first, it.second) } ?: ""
            TransactionField.REFERENCE -> transaction.reference ?: ""
            TransactionField.IS_RECURRING -> transaction.isRecurring.toString()
            TransactionField.EXCLUDED_FROM_ANALYTICS -> transaction.excludedFromAnalytics.toString()
            TransactionField.CURRENCY -> transaction.currency
            // Tags aren't on the entity; the engine can't see them.
            TransactionField.TAGS -> ""
        }
    }

    private fun compareNumeric(value1: String, value2: String): Int {
        // Trimmed, as the import check trims before it accepts a date or number.
        val expected = value2.trim()
        return try {
            BigDecimal(value1).compareTo(BigDecimal(expected))
        } catch (e: NumberFormatException) {
            value1.compareTo(expected)
        }
    }

    private fun applyActions(
        transaction: TransactionEntity,
        actions: List<RuleAction>,
        currentLocation: Pair<Double, Double>? = null,
        categoryCompatibilityCheck: ((categoryName: String, type: TransactionType) -> Boolean)? = null
    ): Triple<TransactionEntity, Pair<Double, Double>?, List<FieldModification>> {
        var modifiedTransaction = transaction
        var workingLocation = currentLocation
        val modifications = mutableListOf<FieldModification>()
        var explicitCategoryChanged = false
        var typeChanged = false

        for (action in actions) {
            // Skip BLOCK actions as they don't modify the transaction
            if (action.actionType == ActionType.BLOCK) {
                continue
            }

            // Tags live in their own table, so the entity can't change here.
            // Always record the modification; the persisting site applies it
            // via TagRepository (see applyTagActions).
            if (action.field == TransactionField.TAGS) {
                val isTagAction = action.actionType == ActionType.ADD_TAG ||
                    action.actionType == ActionType.REMOVE_TAG
                if (isTagAction && action.value.isNotBlank()) {
                    modifications.add(
                        FieldModification(
                            field = TransactionField.TAGS,
                            oldValue = null,
                            newValue = action.value.trim(),
                            actionType = action.actionType
                        )
                    )
                }
                continue
            }

            // Location lives in transaction_locations table, so record the
            // modification and track workingLocation for downstream rules.
            if (action.field == TransactionField.LOCATION) {
                val oldVal = workingLocation?.let { LocationUtils.formatCoordinates(it.first, it.second) }
                when (action.actionType) {
                    ActionType.SET -> {
                        val coords = LocationUtils.parseCoordinates(action.value)
                        if (coords != null) {
                            val formatted = LocationUtils.formatCoordinates(coords.first, coords.second)
                            if (oldVal != formatted) {
                                workingLocation = coords
                                modifications.add(
                                    FieldModification(
                                        field = TransactionField.LOCATION,
                                        oldValue = oldVal,
                                        newValue = formatted,
                                        actionType = ActionType.SET
                                    )
                                )
                            }
                        }
                    }
                    ActionType.CLEAR -> {
                        if (workingLocation != null) {
                            workingLocation = null
                            modifications.add(
                                FieldModification(
                                    field = TransactionField.LOCATION,
                                    oldValue = oldVal,
                                    newValue = "",
                                    actionType = ActionType.CLEAR
                                )
                            )
                        }
                    }
                    else -> {}
                }
                continue
            }

            val oldValue = getFieldValue(modifiedTransaction, null, action.field, workingLocation)
            val (newTransaction, newValue) = applyAction(modifiedTransaction, action)

            if (oldValue != newValue) {
                if (action.field == TransactionField.CATEGORY) explicitCategoryChanged = true
                if (action.field == TransactionField.TYPE) typeChanged = true
                modifiedTransaction = newTransaction
                modifications.add(
                    FieldModification(
                        field = action.field,
                        oldValue = oldValue.takeIf { it.isNotBlank() },
                        newValue = newValue,
                        actionType = action.actionType
                    )
                )
            }
        }

        // If TYPE changed without an explicit CATEGORY action, ensure the category remains compatible with the new type.
        if (typeChanged && !explicitCategoryChanged && categoryCompatibilityCheck != null) {
            if (!categoryCompatibilityCheck(modifiedTransaction.category, modifiedTransaction.transactionType)) {
                val fallbackCategory = when (modifiedTransaction.transactionType) {
                    TransactionType.INVESTMENT -> "Investment"
                    TransactionType.INCOME -> "Income"
                    else -> "Others"
                }
                if (modifiedTransaction.category != fallbackCategory) {
                    val oldCat = modifiedTransaction.category
                    modifiedTransaction = modifiedTransaction.copy(category = fallbackCategory)
                    modifications.add(
                        FieldModification(
                            field = TransactionField.CATEGORY,
                            oldValue = oldCat.takeIf { it.isNotBlank() },
                            newValue = fallbackCategory,
                            actionType = ActionType.SET
                        )
                    )
                }
            }
        }

        return Triple(modifiedTransaction, workingLocation, modifications)
    }

    private fun applyAction(
        transaction: TransactionEntity,
        action: RuleAction
    ): Pair<TransactionEntity, String> {
        return when (action.field) {
            TransactionField.CATEGORY -> {
                val newValue = when (action.actionType) {
                    ActionType.SET -> action.value
                    ActionType.CLEAR -> ""
                    else -> transaction.category
                }
                transaction.copy(category = newValue) to newValue
            }
            TransactionField.MERCHANT -> {
                val newValue = when (action.actionType) {
                    ActionType.SET -> action.value
                    ActionType.APPEND -> "${transaction.merchantName}${action.value}"
                    ActionType.PREPEND -> "${action.value}${transaction.merchantName}"
                    ActionType.CLEAR -> ""
                    else -> transaction.merchantName
                }
                transaction.copy(merchantName = newValue) to newValue
            }
            TransactionField.NARRATION -> {
                val newValue = when (action.actionType) {
                    ActionType.SET -> action.value
                    ActionType.APPEND -> "${transaction.description ?: ""}${action.value}"
                    ActionType.PREPEND -> "${action.value}${transaction.description ?: ""}"
                    ActionType.CLEAR -> ""
                    else -> transaction.description ?: ""
                }
                transaction.copy(description = newValue) to newValue
            }
            TransactionField.TYPE -> {
                val newType = when (action.actionType) {
                    // Fall back to the existing type if the stored value isn't a known TransactionType.
                    ActionType.SET -> parseRuleTransactionType(action.value) ?: transaction.transactionType
                    else -> transaction.transactionType
                }
                transaction.copy(transactionType = newType) to newType.name
            }
            TransactionField.BANK_NAME -> {
                // The account a transaction belongs to is identified by its bank name.
                val newValue = when (action.actionType) {
                    ActionType.SET -> action.value
                    ActionType.CLEAR -> ""
                    else -> transaction.bankName ?: ""
                }
                transaction.copy(bankName = newValue.takeIf { it.isNotBlank() }).withOwnLegOf(transaction) to newValue
            }
            TransactionField.ACCOUNT -> {
                val parts = action.value.split("||")
                if (action.actionType == ActionType.SET && parts.size == 2 &&
                    parts[0].isNotBlank() && parts[1].isNotBlank()
                ) {
                    val bank = parts[0].trim()
                    val last4 = parts[1].trim()
                    transaction.copy(bankName = bank, accountNumber = last4).withOwnLegOf(transaction) to "$bank||$last4"
                } else {
                    transaction to getFieldValue(transaction, null, TransactionField.ACCOUNT)
                }
            }
            TransactionField.REFERENCE -> {
                val newValue = when (action.actionType) {
                    ActionType.SET -> action.value
                    ActionType.CLEAR -> ""
                    else -> transaction.reference ?: ""
                }
                transaction.copy(reference = newValue.takeIf { it.isNotBlank() }) to newValue
            }
            TransactionField.IS_RECURRING -> {
                val newBool = when (action.actionType) {
                    ActionType.SET -> action.value.trim().equals("true", ignoreCase = true)
                    else -> transaction.isRecurring
                }
                transaction.copy(isRecurring = newBool) to newBool.toString()
            }
            TransactionField.EXCLUDED_FROM_ANALYTICS -> {
                val newBool = when (action.actionType) {
                    ActionType.SET -> action.value.trim().equals("true", ignoreCase = true)
                    else -> transaction.excludedFromAnalytics
                }
                transaction.copy(excludedFromAnalytics = newBool) to newBool.toString()
            }
            TransactionField.CURRENCY -> {
                val newCurrency = when (action.actionType) {
                    ActionType.SET -> action.value.trim().uppercase().takeIf { it.length == 3 } ?: transaction.currency
                    else -> transaction.currency
                }
                transaction.copy(currency = newCurrency) to newCurrency
            }
            else -> transaction to getFieldValue(transaction, null, action.field)
        }
    }

    fun serializeConditions(conditions: List<RuleCondition>): String {
        return json.encodeToString(conditions)
    }

    fun deserializeConditions(conditionsJson: String): List<RuleCondition> {
        return try {
            json.decodeFromString(conditionsJson)
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun serializeActions(actions: List<RuleAction>): String {
        return json.encodeToString(actions)
    }

    fun deserializeActions(actionsJson: String): List<RuleAction> {
        return try {
            json.decodeFromString(actionsJson)
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun serializeFieldModifications(modifications: List<FieldModification>): String {
        return json.encodeToString(modifications)
    }

    fun deserializeFieldModifications(modificationsJson: String): List<FieldModification> {
        return try {
            json.decodeFromString(modificationsJson)
        } catch (e: Exception) {
            emptyList()
        }
    }

    private companion object {
        val TIME_FIELDS = setOf(
            TransactionField.TRANSACTION_HOUR,
            TransactionField.TRANSACTION_TIME,
            TransactionField.TRANSACTION_DAY_OF_WEEK,
            TransactionField.TRANSACTION_DAY_OF_MONTH,
            TransactionField.TRANSACTION_DATE
        )
        val WHOLE_NUMBER_FIELDS = setOf(
            TransactionField.TRANSACTION_HOUR,
            TransactionField.TRANSACTION_DAY_OF_WEEK,
            TransactionField.TRANSACTION_DAY_OF_MONTH
        )

        /** "05, 7" as "5,7": each comma-separated whole number without padding; other text is kept. */
        private fun String.plainInts() = split(",").joinToString(",") { it.trim().toIntOrNull()?.toString() ?: it.trim() }
    }
}

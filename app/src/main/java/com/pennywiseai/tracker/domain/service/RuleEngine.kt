package com.pennywiseai.tracker.domain.service

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.rules.isPairedTransferLeg
import com.pennywiseai.tracker.data.mapper.withOwnLegOf
import com.pennywiseai.tracker.domain.model.rule.*
import com.pennywiseai.tracker.utils.toLatinDigits
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RuleEngine @Inject constructor() {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Compiled REGEX_MATCHES patterns, one per distinct rule pattern: batch apply and
     * SMS ingestion evaluate the same conditions for every transaction. A pattern that
     * fails to compile throws from the factory and isn't cached.
     */
    private val regexCache = ConcurrentHashMap<String, Regex>()

    fun evaluateRules(
        transaction: TransactionEntity,
        smsText: String?,
        rules: List<TransactionRule>,
        merchantAliases: Map<String, String> = emptyMap()
    ): Pair<TransactionEntity, List<RuleApplication>> {
        val sortedRules = rules
            .filter { it.isActive }
            .sortedWith(APPLY_ORDER)

        var modifiedTransaction = transaction
        val applications = mutableListOf<RuleApplication>()

        for (rule in sortedRules) {
            if (evaluateConditions(modifiedTransaction, smsText, rule.conditions, merchantAliases)) {
                val (newTransaction, fieldMods) = applyActions(modifiedTransaction, rule.actions)

                if (fieldMods.isNotEmpty()) {
                    modifiedTransaction = newTransaction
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
     * Checks if a transaction should be blocked based on blocking rules.
     * Returns the first blocking rule that matches, or null if no blocking rules match.
     */
    fun shouldBlockTransaction(
        transaction: TransactionEntity,
        smsText: String?,
        rules: List<TransactionRule>,
        merchantAliases: Map<String, String> = emptyMap()
    ): TransactionRule? {
        // Filter for rules that have a BLOCK action
        val blockingRules = rules
            .filter { it.isActive }
            .filter { rule ->
                rule.actions.any { action -> action.actionType == ActionType.BLOCK }
            }
            .sortedWith(APPLY_ORDER)

        // Return the first rule that matches the conditions
        for (rule in blockingRules) {
            if (evaluateConditions(transaction, smsText, rule.conditions, merchantAliases)) {
                return rule
            }
        }

        return null
    }

    private fun evaluateConditions(
        transaction: TransactionEntity,
        smsText: String?,
        conditions: List<RuleCondition>,
        merchantAliases: Map<String, String>
    ): Boolean {
        if (conditions.isEmpty()) return false

        // Each condition (after the first) carries a logicalOperator describing how it
        // combines with the running result so far. Evaluation is left-to-right with no
        // precedence — "A AND B OR C" reads as "(A AND B) OR C" — which matches the
        // most common user intent of "either these together, or that".
        var result = evaluateCondition(transaction, smsText, conditions.first(), merchantAliases)
        for (i in 1 until conditions.size) {
            val condition = conditions[i]
            val condResult = evaluateCondition(transaction, smsText, condition, merchantAliases)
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
        merchantAliases: Map<String, String>
    ): Boolean {
        // No SMS (a file import, a manual entry): an SMS-text condition can't hold,
        // not even a negative one, or "SMS text doesn't contain X" would block every row.
        if (savedCondition.field == TransactionField.SMS_TEXT && smsText == null) return false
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
        val fieldValue = getFieldValue(transaction, smsText, condition.field).let { if (wholeNumbers) it.plainInts() else it }
        val matchesRaw = matches(fieldValue, condition)

        // A merchant is also known by the name the user gave it. The condition may hold for
        // either name, or for a negative operator, for both ("not contains X" mustn't start
        // matching because one of the two names lacks X).
        val alias = if (condition.field == TransactionField.MERCHANT && condition.operator in ALIAS_OPERATORS) {
            merchantAliases[fieldValue]?.takeIf { it.isNotBlank() && it != fieldValue }
        } else null
        if (alias == null) return matchesRaw
        val matchesAlias = matches(alias, condition)
        return if (condition.operator in NEGATIVE_OPERATORS) matchesRaw && matchesAlias else matchesRaw || matchesAlias
    }

    private fun matches(fieldValue: String, condition: RuleCondition): Boolean {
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
            ConditionOperator.REGEX_MATCHES ->
                // A pattern that doesn't compile matches nothing, rather than failing the caller.
                runCatching { fieldValue.matches(regexCache.getOrPut(condition.value) { Regex(condition.value) }) }
                    .getOrDefault(false)
            ConditionOperator.IS_EMPTY -> fieldValue.isBlank()
            ConditionOperator.IS_NOT_EMPTY -> fieldValue.isNotBlank()
        }
    }

    /**
     * Returns the string value of a [TransactionField] for a given transaction.
     * For [TransactionField.ACCOUNT] returns `"BankName||Last4"`, or empty if bank/account is null.
     */
    private fun getFieldValue(
        transaction: TransactionEntity,
        smsText: String?,
        field: TransactionField
    ): String {
        return when (field) {
            TransactionField.AMOUNT -> transaction.amount.toString()
            TransactionField.TYPE -> transaction.transactionType.name
            TransactionField.CATEGORY -> transaction.category ?: ""
            TransactionField.MERCHANT -> transaction.merchantName
            TransactionField.NARRATION -> transaction.description ?: ""
            TransactionField.SMS_TEXT -> smsText ?: ""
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
                // The picker keys a Cash account by its whole name ("Trip 2026").
                val last4 = transaction.accountNumber?.shortAccountNumber()
                if (bank != null && last4 != null) "$bank||$last4" else ""
            }
            // Tags aren't on the entity; the engine can't see them.
            TransactionField.TAGS -> ""
            TransactionField.TRANSFER_FROM_ACCOUNT ->
                transaction.fromAccount?.let { "${transaction.fromBankName.orEmpty()}||$it" } ?: ""
            TransactionField.TRANSFER_TO_ACCOUNT ->
                transaction.toAccount?.let { "${transaction.toBankName.orEmpty()}||$it" } ?: ""
            TransactionField.EXCLUDE_FROM_ANALYTICS -> transaction.excludedFromAnalytics.toString()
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
        actions: List<RuleAction>
    ): Pair<TransactionEntity, List<FieldModification>> {
        var modifiedTransaction = transaction
        val modifications = mutableListOf<FieldModification>()

        // A transfer-leg action only applies to a transfer, so let a TYPE action in
        // the same rule land first regardless of the order the user listed them.
        for (action in actions.sortedBy { it.field != TransactionField.TYPE }) {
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

            val oldValue = if (setsTrackedAccount(action)) {
                trackedAccountValue(modifiedTransaction)
            } else {
                getFieldValue(modifiedTransaction, null, action.field)
            }
            val (newTransaction, newValue) = applyAction(modifiedTransaction, action)
            // A picked account's short "Bank||Last4" can read the same before and
            // after a real move (two Cash accounts ending alike, a null number
            // becoming ""), so its row decides.
            val changed = if (setsTrackedAccount(action)) {
                newTransaction != modifiedTransaction
            } else {
                oldValue != newValue
            }

            if (changed) {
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

        return modifiedTransaction to modifications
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
                    else -> transaction.category ?: ""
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
                // A picked account ("Bank||Last4") moves the row to that account,
                // bank and number together, as picking it in the editor does.
                val account = parseRuleAccountKey(action.value)
                if (action.actionType == ActionType.SET && account != null) {
                    val (bank, last4) = account
                    // A stored full number already ending in the picked last four stays
                    // as is. A Cash account's name can be any length ("Home 2026" vs
                    // "Cash||2026"), so anything but a digits-only number must match
                    // whole, and "" must replace a null number.
                    val sameNumber = transaction.accountNumber == last4 ||
                        (last4.length == 4 && transaction.accountNumber?.shortAccountNumber() == last4)
                    // One leg of a linked transfer moves only its own account, found by
                    // matching it against the pair's shared from/to. Moved alone it would
                    // match neither and drop out of both balances, so it stays put.
                    val updated = if ((transaction.bankName == bank && sameNumber) || transaction.isPairedTransferLeg) {
                        transaction
                    } else {
                        transaction.copy(bankName = bank, accountNumber = last4).withOwnLegOf(transaction)
                    }
                    return updated to action.value
                }
                // A rule saved before the picker holds a free-text bank name, which
                // sets the bank name alone.
                val newValue = when (action.actionType) {
                    ActionType.SET -> action.value
                    ActionType.CLEAR -> ""
                    else -> transaction.bankName ?: ""
                }
                transaction.copy(bankName = newValue.takeIf { it.isNotBlank() }).withOwnLegOf(transaction) to newValue
            }
            TransactionField.TRANSFER_FROM_ACCOUNT,
            TransactionField.TRANSFER_TO_ACCOUNT -> {
                val account = parseRuleAccountKey(action.value)
                if (action.actionType != ActionType.SET || account == null ||
                    transaction.transactionType != TransactionType.TRANSFER
                ) {
                    return transaction to getFieldValue(transaction, null, action.field)
                }
                val (bank, last4) = account
                val updated = if (action.field == TransactionField.TRANSFER_TO_ACCOUNT) {
                    transaction.copy(toAccount = last4, toBankName = bank)
                } else {
                    transaction.copy(fromAccount = last4, fromBankName = bank)
                }
                updated to action.value
            }
            TransactionField.EXCLUDE_FROM_ANALYTICS -> {
                val excluded = transaction.excludedFromAnalytics || action.actionType == ActionType.SET
                transaction.copy(excludedFromAnalytics = excluded) to excluded.toString()
            }
            else -> transaction to getFieldValue(transaction, null, action.field)
        }
    }

    /** A SET on the account field whose value is a picked "Bank||Last4" account. */
    private fun setsTrackedAccount(action: RuleAction): Boolean =
        action.field == TransactionField.BANK_NAME &&
            action.actionType == ActionType.SET &&
            parseRuleAccountKey(action.value) != null

    private fun trackedAccountValue(transaction: TransactionEntity): String =
        "${transaction.bankName.orEmpty()}||${transaction.accountNumber?.shortAccountNumber().orEmpty()}"

    /** A digits-only bank number shortens to its last four; a Cash account's name stays whole. */
    private fun String.shortAccountNumber(): String = if (all(Char::isDigit)) takeLast(4) else this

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

    private companion object {
        /** Oldest first, so of equal-priority rules the newest is applied last and wins a field both set. */
        val APPLY_ORDER = compareBy<TransactionRule>({ it.priority }, { it.createdAt }, { it.id })

        val NEGATIVE_OPERATORS = setOf(
            ConditionOperator.NOT_CONTAINS, ConditionOperator.NOT_EQUALS, ConditionOperator.NOT_IN
        )
        val ALIAS_OPERATORS = NEGATIVE_OPERATORS + setOf(
            ConditionOperator.CONTAINS, ConditionOperator.EQUALS, ConditionOperator.STARTS_WITH,
            ConditionOperator.ENDS_WITH, ConditionOperator.REGEX_MATCHES, ConditionOperator.IN
        )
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

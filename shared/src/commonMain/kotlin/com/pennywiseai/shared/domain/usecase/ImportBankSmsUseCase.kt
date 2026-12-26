package com.pennywiseai.shared.domain.usecase

import com.pennywiseai.shared.data.local.dao.DuplicateSmsTransactionException
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedAccountCaptureAliasEntity
import com.pennywiseai.shared.data.local.entity.accountSupportsLowBalanceAlert
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.data.repository.SharedAccountRepository
import com.pennywiseai.shared.data.repository.SharedCategoryRepository
import com.pennywiseai.shared.data.repository.SharedMerchantMappingRepository
import com.pennywiseai.shared.data.repository.SharedRuleRepository
import com.pennywiseai.shared.data.repository.SharedTransactionRepository
import com.pennywiseai.shared.data.util.currentTimeMillis
import com.pennywiseai.shared.domain.cards.ReportedCardCredit
import com.pennywiseai.shared.domain.mapping.SharedCategoryMapping
import com.pennywiseai.shared.domain.merchants.MerchantClassifier
import com.pennywiseai.shared.domain.money.MinorUnits
import com.pennywiseai.shared.domain.rules.RuleAccountIdentity
import com.pennywiseai.shared.domain.rules.RuleCalendarTime
import com.pennywiseai.shared.domain.rules.RuleTextEvidence
import com.pennywiseai.shared.domain.rules.SharedRuleApplicationDraft
import com.pennywiseai.shared.domain.rules.SharedRuleEvaluator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone

sealed class BankSmsImportResult {
    data class Saved(val transaction: SharedTransaction, val crossedLowBalance: Boolean = false) : BankSmsImportResult()
    data object Duplicate : BankSmsImportResult()
    data object IgnoredAccount : BankSmsImportResult()
    data object BlockedByRule : BankSmsImportResult()
    /** Not from a bank PennyWise knows. */
    data object NotATransaction : BankSmsImportResult()
    /** A balance-only alert: the account's balance was recorded, no transaction. */
    data object BalanceOnly : BankSmsImportResult()
    /** A balance-only report left the account's current amount and source unchanged. */
    data object BalanceUnchanged : BankSmsImportResult()
    /** A saved balance-only alert also crossed the configured low balance. */
    data object LowBalanceOnly : BankSmsImportResult()
    /**
     * From a known bank, but no transaction in it: an OTP, a promo, or a format the parser misses.
     * [reviewable]: it still reads like money moving, so it's worth holding for the user to add.
     */
    data class Unparsed(val bankName: String, val reviewable: Boolean = false) : BankSmsImportResult()
}

data class IgnoredSmsAccount(val bankName: String, val accountLast4: String)

data class BankSmsPreview(
    val bankName: String,
    val transactionType: String,
    val amountMinor: Long?,
    val currency: String,
    val merchantName: String?
)

/**
 * Saves one bank SMS handed over by iOS Shortcuts — the iOS twin of Android's
 * `SmsTransactionProcessor`: parse with parser-core, dedupe on the same
 * transaction hash formula, apply the category mapping, merchant mappings and Smart
 * Rules, then record the balance the SMS reports.
 *
 * The caller supplies the accounts opted out of SMS capture.
 */
class ImportBankSmsUseCase internal constructor(
    private val transactionRepository: SharedTransactionRepository,
    private val accountRepository: SharedAccountRepository,
    private val merchantMappingRepository: SharedMerchantMappingRepository,
    private val ruleRepository: SharedRuleRepository,
    private val categoryRepository: SharedCategoryRepository,
    private val captureAlias: suspend (bank: String, last4: String, currency: String) -> SharedAccountCaptureAliasEntity?,
    private val write: suspend (SharedTransaction, String, SharedRuleApplicationDraft?, ReportedCardCredit?) -> Long
) {
    constructor(
        transactionRepository: SharedTransactionRepository,
        accountRepository: SharedAccountRepository,
        merchantMappingRepository: SharedMerchantMappingRepository,
        ruleRepository: SharedRuleRepository,
        categoryRepository: SharedCategoryRepository,
        captureAlias: suspend (bank: String, last4: String, currency: String) -> SharedAccountCaptureAliasEntity? = { _, _, _ -> null }
    ) : this(
        transactionRepository, accountRepository, merchantMappingRepository, ruleRepository, categoryRepository, captureAlias,
        write = { transaction, body, _, _ -> transactionRepository.insert(transaction, sourceSmsBody = body) }
    )

    suspend fun execute(
        sender: String?,
        body: String,
        receivedAtEpochMillis: Long,
        ignoredAccounts: List<IgnoredSmsAccount> = emptyList()
    ): BankSmsImportResult {
        // A text saved whole before (read by the AI, or added from review) carries the text's
        // fingerprint: the same text again is that transaction, whatever reads it now.
        if (transactionRepository.getByHash(AiSmsValidator.aiTransactionHash(body)) != null) {
            return BankSmsImportResult.Duplicate
        }
        val parsed = when (val attempt = parseBankSms(sender, body, receivedAtEpochMillis)) {
            BankParseAttempt.NoParser -> return BankSmsImportResult.NotATransaction
            is BankParseAttempt.NoTransaction ->
                return BankSmsImportResult.Unparsed(attempt.bankName, looksLikeTransaction(sender, attempt.bankName, body))
            is BankParseAttempt.Parsed -> attempt.sms
        }

        return withCaptureLock { save(parsed, body, receivedAtEpochMillis, ignoredAccounts = ignoredAccounts, allowAlias = true) }
    }

    /**
     * Saves what the on-device model read from an SMS [execute] couldn't parse
     * (NotATransaction or Unparsed), through the same dedupe, mappings and rules,
     * marked with [AiSmsValidator.AI_NOTE]. [knownBank] is the bank an Unparsed
     * result named. A reading the validator rejects saves nothing: Unparsed.
     */
    suspend fun executeAiReading(
        body: String,
        receivedAtEpochMillis: Long,
        reading: AiSmsReading,
        knownBank: String?,
        ignoredAccounts: List<IgnoredSmsAccount> = emptyList()
    ): BankSmsImportResult {
        val parsed = AiSmsValidator.validate(body, reading, knownBank)
            ?: return BankSmsImportResult.Unparsed(knownBank ?: reading.bankName?.trim().orEmpty())
        return withCaptureLock { save(parsed, body, receivedAtEpochMillis, AiSmsValidator.AI_NOTE, ignoredAccounts) }
    }

    /** Runs only after the user reviews a draft. It follows normal deduplication and account exclusions. */
    suspend fun confirmTaught(
        catalog: String,
        sender: String?,
        body: String,
        receivedAtEpochMillis: Long,
        ignoredAccounts: List<IgnoredSmsAccount>
    ): BankSmsImportResult {
        val parsed = TaughtBankSms.match(catalog, sender, body, receivedAtEpochMillis)
            ?: return BankSmsImportResult.NotATransaction
        return withCaptureLock { save(parsed, body, receivedAtEpochMillis, ignoredAccounts = ignoredAccounts) }
    }

    private suspend fun save(
        parsed: ParsedBankSms,
        body: String,
        receivedAt: Long,
        note: String? = null,
        ignoredAccounts: List<IgnoredSmsAccount>,
        allowAlias: Boolean = false
    ): BankSmsImportResult {
        val target = if (ignoredAccounts.isEmpty() || parsed.accountLast4 == null) null else linkedDebitAccount(parsed.bankName, parsed.accountLast4)
        val alias = parsed.accountLast4
            ?.takeIf { allowAlias && !parsed.isFromCard && !parsed.isMobileWallet && parsed.type != "CREDIT" }
            ?.let { suffix -> captureAlias(parsed.bankName, suffix, parsed.accountCurrency ?: parsed.currency) }
        if (ignoredAccounts.any { account ->
                val ignoresRaw = account.bankName.equals(parsed.bankName, ignoreCase = true) &&
                    (account.accountLast4 == parsed.accountLast4 || account.accountLast4 == target)
                val ignoresAlias = alias != null && account.bankName.equals(alias.targetBank, ignoreCase = true) &&
                    account.accountLast4 == alias.targetLast4
                ignoresRaw || ignoresAlias
            }) return BankSmsImportResult.IgnoredAccount

        // Federal Bank's balance-only alert has no spend in it (Android books it as a ₹0 expense).
        if (parsed.type == "BALANCE_UPDATE") {
            val report = prepareBalanceReport(parsed, receivedAt, alias) ?: return BankSmsImportResult.Unparsed(parsed.bankName)
            accountRepository.insertBalance(report.row)
            return when {
                report.crossedLowBalance -> BankSmsImportResult.LowBalanceOnly
                report.changesCurrentBalance -> BankSmsImportResult.BalanceOnly
                else -> BankSmsImportResult.BalanceUnchanged
            }
        }
        // A soft-deleted row also matches: the user removed it, so don't bring it back (as Android).
        if (transactionRepository.getByHash(parsed.transactionHash) != null) return BankSmsImportResult.Duplicate

        val type = SharedTransactionType.fromStorage(parsed.type)
        val merchant = parsed.merchant?.let(::normalizeMerchantName) ?: "Unknown Merchant"
        val defaultCategory = parsed.merchant?.let { SharedCategoryMapping.determineCategory(it, type.name) } ?: "Others"
        val mappedCategory = merchantMappingRepository.getByMerchant(merchant)?.category
            ?.takeIf { category ->
                val kind = categoryRepository.observeCategories().first().firstOrNull { it.name == category }?.isIncome
                MerchantClassifier.canApply(merchant, kind, type.name)
            }
        // Evaluate against the same currency-tagged amount that would be written to the ledger.
        val amountMinor = toMinor(parsed.amount, parsed.currency)
        val rules = ruleRepository.observeRules().first()
        // The Message automation can supply the time it ran, without the bank's transaction clock.
        val ruleLocalTimestamp = RuleCalendarTime.fromEpoch(receivedAt, TimeZone.currentSystemDefault(), hasClock = false)?.encode()
        val ledgerBank = alias?.targetBank ?: parsed.bankName
        val ledgerSuffix = alias?.targetLast4 ?: parsed.accountLast4
        val subject = SharedRuleEvaluator.Subject(
            merchant, parsed.bankName, mappedCategory ?: defaultCategory, type.name, amountMinor, parsed.currency, ruleLocalTimestamp,
            accountKey = RuleAccountIdentity.ledgerKey(ledgerBank, ledgerSuffix, parsed.transactionHash)
        )
        val text = RuleTextEvidence.originalBankMessage(body)
        if (SharedRuleEvaluator.blocksBankCapture(rules, subject, text)) return BankSmsImportResult.BlockedByRule
        val rule = SharedRuleEvaluator.firstMatch(rules, subject, text)
        val finalType = rule?.transactionType?.let { raw -> SharedTransactionType.entries.firstOrNull { it.name == raw } } ?: type

        if (amountMinor == null) return BankSmsImportResult.Unparsed(parsed.bankName)
        val now = currentTimeMillis()
        val transaction = SharedTransaction(
            amountMinor = amountMinor,
            merchantName = merchant,
            category = rule?.category ?: mappedCategory ?: defaultCategory,
            transactionType = finalType,
            occurredAtEpochMillis = receivedAt,
            note = note,
            currency = parsed.currency,
            transactionHash = parsed.transactionHash,
            reference = parsed.reference,
            bankName = ledgerBank,
            accountLast4 = ledgerSuffix,
            // Only a balance in the row's own currency: a USD spend's JOD balance stays on the account.
            balanceAfterMinor = parsed.balance
                ?.takeIf { (parsed.accountCurrency ?: parsed.currency).equals(parsed.currency, ignoreCase = true) }
                ?.let { toMinor(it, parsed.currency) },
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
            ruleLocalTimestamp = ruleLocalTimestamp
        )
        // A ledger write can rederive an opening-balance account. Compare the bank's
        // report against the balance the user had immediately before this message.
        val report = prepareBalanceReport(parsed, receivedAt, alias)
        val id = try {
            write(transaction, body, rule?.application(subject, transaction), parsed.reportedCredit(receivedAt))
        } catch (_: DuplicateSmsTransactionException) {
            return BankSmsImportResult.Duplicate
        }
        if (report != null) accountRepository.insertBalance(report.row.copy(transactionId = id))
        return BankSmsImportResult.Saved(transaction.copy(id = id), report?.crossedLowBalance == true)
    }

    private data class BalanceReport(
        val row: SharedAccountBalanceEntity,
        val crossedLowBalance: Boolean,
        val changesCurrentBalance: Boolean
    )

    /** Resolves and compares a bank-reported balance under the capture lock. */
    private suspend fun prepareBalanceReport(
        parsed: ParsedBankSms, receivedAt: Long, alias: SharedAccountCaptureAliasEntity?
    ): BalanceReport? {
        val balance = parsed.balance ?: return null
        val last4 = alias?.targetLast4 ?: targetAccountLast4(parsed) ?: return null
        val bank = alias?.targetBank ?: parsed.bankName
        val existing = accountRepository.getLatestBalance(bank, last4)
        // The account keeps its own currency (Android's processBalanceUpdate): a USD
        // spend on an INR card must not relabel the INR balance as USD.
        val reportedCurrency = parsed.accountCurrency ?: parsed.currency
        val currency = existing?.currency ?: reportedCurrency
        val now = currentTimeMillis()
        if (!currency.equals(reportedCurrency, true) || receivedAt > now) return null
        val balanceMinor = toMinor(balance, currency) ?: return null
        val isCreditCard = existing?.isCreditCard ?: (parsed.type == "CREDIT")
        val threshold = existing?.lowBalanceThresholdMinor?.takeIf { accountSupportsLowBalanceAlert(isCreditCard, existing.accountType) }
        val crossed = existing != null && threshold != null && parsed.type != "CREDIT" && receivedAt >= existing.timestampEpochMillis &&
            existing.balanceMinor > threshold && balanceMinor <= threshold
        val changesCurrentBalance = existing == null || (receivedAt >= existing.timestampEpochMillis &&
            (existing.balanceMinor != balanceMinor || existing.openingBalanceMinor != null))
        return BalanceReport(
            SharedAccountBalanceEntity(
                bankName = bank,
                accountLast4 = last4,
                timestampEpochMillis = receivedAt,
                balanceMinor = balanceMinor,
                isCreditCard = isCreditCard,
                accountType = existing?.accountType,
                currency = currency,
                createdAtEpochMillis = now,
                lowBalanceThresholdMinor = threshold
            ), crossed, changesCurrentBalance
        )
    }

    /** A debit-card spend moves money in the card's linked account (Android's card routing). */
    private suspend fun targetAccountLast4(parsed: ParsedBankSms): String? {
        val last4 = parsed.accountLast4 ?: return if (parsed.isMobileWallet) WALLET_ACCOUNT else null
        if (!parsed.isFromCard) return last4
        return linkedDebitAccount(parsed.bankName, last4) ?: last4
    }

    private suspend fun linkedDebitAccount(bank: String, last4: String): String? {
        val card = accountRepository.observeCards().first()
            .firstOrNull { it.bankName.equals(bank, ignoreCase = true) && it.cardLast4 == last4 && it.cardType == "DEBIT" }
        return card?.accountLast4
    }

    companion object {
        /** The same bank parser used for import, without opening or changing the ledger. */
        fun preview(sender: String?, body: String, receivedAt: Long): BankSmsPreview? {
            val parsed = (parseBankSms(sender, body, receivedAt) as? BankParseAttempt.Parsed)?.sms ?: return null
            return BankSmsPreview(
                bankName = parsed.bankName,
                transactionType = parsed.type,
                amountMinor = if (parsed.type == "BALANCE_UPDATE") null else toMinor(parsed.amount, parsed.currency),
                currency = parsed.currency,
                merchantName = parsed.merchant?.let(::normalizeMerchantName)
            )
        }

        /** Android's AccountBalanceEntity.WALLET_ACCOUNT_MARKER: a mobile wallet is one account. */
        const val WALLET_ACCOUNT = "WALLET"

        private val saveLock = Mutex()

        /** Protect routing/ignore checks and both ledger writes from concurrent account changes. */
        internal suspend fun <T> withCaptureLock(block: suspend () -> T): T = saveLock.withLock { block() }

        /** "450.00" INR → 45000, "1.235" JOD → 1235: value × 10^digits of [currency] (MinorUnits). */
        internal fun toMinor(plainAmount: String, currency: String): Long? = MinorUnits.fromPlain(plainAmount, currency)

        /** Android's ParsedTransactionMapper rule: ALL-CAPS becomes Title Case, mixed case stays. */
        private const val ATM_PREFIX = "ATM - "

        internal fun normalizeMerchantName(name: String): String {
            val trimmed = name.trim()
            // The "ATM - " a parser puts before a withdrawal's place stays as written, as on Android.
            if (trimmed.startsWith(ATM_PREFIX)) return ATM_PREFIX + normalizeMerchantName(trimmed.removePrefix(ATM_PREFIX))
            if (trimmed != trimmed.uppercase()) return trimmed
            return trimmed.lowercase().split(" ").joinToString(" ") { word -> word.replaceFirstChar { it.uppercase() } }
        }
    }
}

internal data class ParsedBankAvailableCredit(val amount: String, val currency: String)

/** What parser-core read from one SMS, flattened to common types (amounts as plain decimals, the currency's places). */
internal data class ParsedBankSms(
    val amount: String,
    val type: String,
    val merchant: String?,
    val reference: String?,
    val accountLast4: String?,
    val balance: String?,
    val bankName: String,
    val transactionHash: String,
    val isFromCard: Boolean,
    val currency: String,
    val accountCurrency: String?,
    val isMobileWallet: Boolean,
    val reportedAvailableCredit: ParsedBankAvailableCredit? = null
) {
    fun reportedCredit(receivedAt: Long): ReportedCardCredit? {
        val observed = reportedAvailableCredit ?: return null
        val suffix = accountLast4?.takeIf { it.length == 4 && it.all { digit -> digit in '0'..'9' } } ?: return null
        // The typed observation identifies a credit card, even when the parser
        // historically classifies its purchase as EXPENSE (National Bank of Egypt).
        if (!isFromCard || isMobileWallet || (type != "CREDIT" && type != "EXPENSE") || receivedAt <= 0) return null
        val cardCurrency = observed.currency
        if (cardCurrency.length != 3 || cardCurrency.any { it !in 'A'..'Z' }) return null
        val digits = MinorUnits.digits(cardCurrency)
        if (observed.amount.substringAfter('.', "").drop(digits).any { it != '0' }) return null
        val minor = ImportBankSmsUseCase.toMinor(observed.amount, cardCurrency)?.takeIf { it >= 0 } ?: return null
        return ReportedCardCredit(bankName, suffix, cardCurrency, minor, receivedAt)
    }
}

internal sealed class BankParseAttempt {
    data object NoParser : BankParseAttempt()
    data class NoTransaction(val bankName: String) : BankParseAttempt()
    data class Parsed(val sms: ParsedBankSms) : BankParseAttempt()
}

/**
 * Runs parser-core's [BankParserFactory] on [body], using [sender] when it names
 * a known bank and otherwise guessing the bank from the body. parser-core's
 * parsers are platform code (JVM and iOS source sets, not common), so this is
 * expect/actual; both actuals compile the one file in src/bankParserMain.
 */
internal expect fun parseBankSms(sender: String?, body: String, receivedAt: Long): BankParseAttempt

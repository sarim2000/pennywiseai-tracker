package com.pennywiseai.tracker.data.csv

import com.opencsv.CSVReader
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import java.io.Reader
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Parses PennyWise's own CSV export format (the 12 columns [CsvExporter] writes)
 * back into [TransactionEntity] rows, so historical data can be re-imported and
 * an export can round-trip.
 *
 * Pure/testable: takes a [Reader] (no Android `Uri`), so it can be exercised from
 * a plain JUnit test with a `StringReader`. The Android side (opening the picked
 * document, dedup against the DB, insertion) lives in `ImportCsvUseCase`.
 *
 * Columns are matched **by header name**, so extra columns or a different column
 * order are tolerated. Only Date, Amount and Type are required; missing optional
 * columns become null/empty (with sensible defaults matching manual entry).
 */
@Singleton
class CsvTransactionImporter @Inject constructor() {

    companion object {
        private val dateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        private val timeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

        // Header labels as written by CsvExporter (matched case-insensitively).
        private const val COL_ID = "ID"
        private const val COL_DATE = "Date"
        private const val COL_TIME = "Time"
        private const val COL_MERCHANT = "Merchant"
        private const val COL_CATEGORY = "Category"
        private const val COL_TYPE = "Type"
        private const val COL_AMOUNT = "Amount"
        private const val COL_CURRENCY = "Currency"
        private const val COL_BANK = "Bank"
        private const val COL_ACCOUNT = "Account"
        private const val COL_BALANCE = "Balance After"
        private const val COL_STATUS = "Status"
        private const val COL_CLASSIFICATION = "Classification"
        private const val COL_TAGS = "Tags"
        private const val COL_GROUP = "Group"
        private const val COL_GOAL = "Goal"
        private const val COL_LINKED_ID = "Linked ID"
        private const val COL_LINKED_AMOUNT = "Linked Amount"
        private const val COL_DESCRIPTION = "Description"
        private const val COL_SMS_BODY = "SMS Body"

        private const val DEFAULT_BANK = "Imported"
        private const val DEFAULT_CATEGORY = "Others"

        /**
         * What makes two entries the same one for an import (#1804): the second, merchant,
         * amount, type, currency, bank and account.
         */
        fun contentKey(
            dateTime: LocalDateTime,
            merchant: String,
            amount: BigDecimal,
            type: TransactionType,
            currency: String,
            bank: String?,
            account: String?
        ): String = listOf(
            dateTime.truncatedTo(java.time.temporal.ChronoUnit.SECONDS),
            merchant.trim(),
            amount.stripTrailingZeros().toPlainString(),
            type,
            currency.trim().uppercase(),
            bankKey(bank),
            account?.trim().orEmpty()
        ).joinToString("\u0001")

        /** [bank] as a parsed row carries it: none reads as [DEFAULT_BANK]. */
        fun bankKey(bank: String?): String = bank?.trim().orEmpty().ifEmpty { DEFAULT_BANK }

        /** Legacy hash stored until #1804 (no bank included). */
        fun legacyHash(row: TransactionEntity): String = with(row) {
            md5("CSV_v1_${dateTime.toLocalDate()}T${dateTime.toLocalTime()}_${merchantName}_${amount}_${transactionType}_${currency}_${accountNumber ?: ""}")
        }

        private fun md5(data: String): String = MessageDigest.getInstance("MD5")
            .digest(data.toByteArray())
            .joinToString("") { "%02x".format(it) }

        fun contentKey(row: TransactionEntity): String = with(row) {
            contentKey(dateTime, merchantName, amount, transactionType, currency, bankName, accountNumber)
        }
    }

    /**
     * Result of parsing a CSV: the successfully parsed [transactions] plus a count
     * (and reasons) for rows that could not be parsed. Nothing is inserted here.
     */
    data class ImportParseResult(
        val transactions: List<TransactionEntity>,
        val failedCount: Int,
        val failureReasons: List<String> = emptyList()
    )

    /**
     * Parses the given CSV [reader]. The first row must be the header; column
     * indices are resolved from it by name. Rows that are blank, or missing a
     * required field, or malformed, are counted as failed rather than throwing.
     * Rows with no Currency cell are booked in [defaultCurrency] (the user's base).
     */
    fun parse(reader: Reader, defaultCurrency: String): ImportParseResult {
        val transactions = mutableListOf<TransactionEntity>()
        val failureReasons = mutableListOf<String>()
        var failedCount = 0
        // Repeated identical rows inside the same file are separate entries (#1804).
        val timesSeen = HashMap<String, Int>()

        CSVReader(reader).use { csvReader ->
            val header = csvReader.readNext()
                ?: return ImportParseResult(emptyList(), 0)

            // Map normalized header label -> column index. Excel's "CSV UTF-8" prefixes
            // the first header with a BOM, which trim() keeps, so strip it explicitly.
            val columnIndex = HashMap<String, Int>()
            header.forEachIndexed { index, name ->
                columnIndex[name.removePrefix("\uFEFF").trim().lowercase()] = index
            }

            fun indexOf(label: String): Int? = columnIndex[label.lowercase()]

            val dateIdx = indexOf(COL_DATE)
            val amountIdx = indexOf(COL_AMOUNT)
            val typeIdx = indexOf(COL_TYPE)

            if (dateIdx == null || amountIdx == null || typeIdx == null) {
                val missing = buildList {
                    if (dateIdx == null) add(COL_DATE)
                    if (amountIdx == null) add(COL_AMOUNT)
                    if (typeIdx == null) add(COL_TYPE)
                }.joinToString(", ")
                return ImportParseResult(
                    transactions = emptyList(),
                    failedCount = 0,
                    failureReasons = listOf(
                        "This doesn't look like an ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} CSV export — missing column(s): $missing"
                    )
                )
            }

            val timeIdx = indexOf(COL_TIME)
            val merchantIdx = indexOf(COL_MERCHANT)
            val categoryIdx = indexOf(COL_CATEGORY)
            val currencyIdx = indexOf(COL_CURRENCY)
            val bankIdx = indexOf(COL_BANK)
            val accountIdx = indexOf(COL_ACCOUNT)
            val balanceIdx = indexOf(COL_BALANCE)
            val statusIdx = indexOf(COL_STATUS)
            val classificationIdx = indexOf(COL_CLASSIFICATION)
            val descriptionIdx = indexOf(COL_DESCRIPTION)
            val smsBodyIdx = indexOf(COL_SMS_BODY)

            var row = csvReader.readNext()
            var rowNumber = 1 // data rows, 1-based (header already consumed)
            while (row != null) {
                // Skip fully blank lines silently (OpenCSV can yield a single empty cell).
                if (row.all { it.isBlank() }) {
                    row = csvReader.readNext()
                    rowNumber++
                    continue
                }

                try {
                    val parsed = parseRow(
                        row = row,
                        dateIdx = dateIdx,
                        timeIdx = timeIdx,
                        merchantIdx = merchantIdx,
                        categoryIdx = categoryIdx,
                        typeIdx = typeIdx,
                        amountIdx = amountIdx,
                        currencyIdx = currencyIdx,
                        bankIdx = bankIdx,
                        accountIdx = accountIdx,
                        balanceIdx = balanceIdx,
                        statusIdx = statusIdx,
                        classificationIdx = classificationIdx,
                        descriptionIdx = descriptionIdx,
                        smsBodyIdx = smsBodyIdx,
                        defaultCurrency = defaultCurrency
                    )
                    val nth = timesSeen.merge(parsed.transactionHash, 1, Int::plus) ?: 1
                    transactions.add(if (nth == 1) parsed else parsed.copy(transactionHash = md5("${parsed.transactionHash}#$nth")))
                } catch (e: Exception) {
                    failedCount++
                    failureReasons.add("Row $rowNumber: ${e.message}")
                }

                row = csvReader.readNext()
                rowNumber++
            }
        }

        return ImportParseResult(transactions, failedCount, failureReasons)
    }

    private fun parseRow(
        row: Array<String>,
        dateIdx: Int,
        timeIdx: Int?,
        merchantIdx: Int?,
        categoryIdx: Int?,
        typeIdx: Int,
        amountIdx: Int,
        currencyIdx: Int?,
        bankIdx: Int?,
        accountIdx: Int?,
        balanceIdx: Int?,
        statusIdx: Int?,
        classificationIdx: Int?,
        descriptionIdx: Int?,
        smsBodyIdx: Int?,
        defaultCurrency: String
    ): TransactionEntity {
        val dateText = row.cell(dateIdx)
            ?: throw IllegalArgumentException("Missing Date")
        val date = try {
            LocalDate.parse(dateText, dateFormatter)
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid Date '$dateText'")
        }

        val timeText = row.cell(timeIdx)
        val time = if (timeText.isNullOrBlank()) {
            LocalTime.MIDNIGHT
        } else {
            try {
                LocalTime.parse(timeText, timeFormatter)
            } catch (e: Exception) {
                throw IllegalArgumentException("Invalid Time '$timeText'")
            }
        }
        val dateTime = LocalDateTime.of(date, time)

        val amountText = row.cell(amountIdx)
            ?: throw IllegalArgumentException("Missing Amount")
        val amount = try {
            BigDecimal(amountText.trim())
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid Amount '$amountText'")
        }
        // Amounts are always positive; direction is carried by Type (matching the
        // export). Reject non-positive values so a hand-crafted CSV using signed
        // debits can't silently corrupt analytics totals — fail the row instead.
        if (amount.signum() <= 0) {
            throw IllegalArgumentException("Amount must be positive: '$amountText'")
        }

        val typeText = row.cell(typeIdx)
            ?: throw IllegalArgumentException("Missing Type")
        val type = parseType(typeText)
            ?: throw IllegalArgumentException("Unknown Type '$typeText'")

        val merchant = row.cell(merchantIdx)?.takeIf { it.isNotBlank() } ?: "Unknown"
        val rawCategory = row.cell(categoryIdx)
        val category = when {
            rawCategory.isNullOrBlank() -> DEFAULT_CATEGORY
            rawCategory.contains(" | ") -> {
                val first = rawCategory.substringBefore(" | ").trim()
                if (first.contains(" (")) first.substringBefore(" (").trim() else first
            }
            rawCategory.contains(" (") && rawCategory.endsWith(")") -> {
                rawCategory.substringBefore(" (").trim()
            }
            else -> rawCategory
        }
        val currency = row.cell(currencyIdx)?.takeIf { it.isNotBlank() } ?: defaultCurrency
        val bank = row.cell(bankIdx)?.takeIf { it.isNotBlank() } ?: DEFAULT_BANK
        val account = row.cell(accountIdx)?.takeIf { it.isNotBlank() }
        val description = row.cell(descriptionIdx)?.takeIf { it.isNotBlank() }
        val balanceAfter = row.cell(balanceIdx)?.takeIf { it.isNotBlank() }?.let {
            try {
                BigDecimal(it.trim())
            } catch (e: Exception) {
                null // balance is best-effort; a bad value shouldn't fail the row
            }
        }

        val isRecurring = row.cell(statusIdx)?.equals("Recurring", ignoreCase = true) == true
        val isBusiness = row.cell(classificationIdx)?.equals("Business", ignoreCase = true) == true
        val profileId = if (isBusiness) ProfileEntity.BUSINESS_ID else null
        val smsBody = row.cell(smsBodyIdx)?.takeIf { it.isNotBlank() }

        return TransactionEntity(
            amount = amount,
            merchantName = merchant,
            category = category,
            transactionType = type,
            dateTime = dateTime,
            description = description,
            smsBody = smsBody,
            bankName = bank,
            smsSender = null,
            accountNumber = account,
            balanceAfter = balanceAfter,
            isRecurring = isRecurring,
            profileId = profileId,
            transactionHash = generateImportHash(
                dateTime = dateTime,
                merchant = merchant,
                amount = amount,
                type = type,
                currency = currency,
                bank = bank,
                account = account
            ),
            currency = currency,
            createdAt = LocalDateTime.now(),
            updatedAt = LocalDateTime.now(),
            isTagReviewed = type !in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)
        )
    }

    /**
     * Maps a Type label back to [TransactionType]. Accepts the export labels
     * ("Income", "Expense", "Credit Card", "Transfer", "Investment") as well as
     * the bare enum names ("CREDIT", etc.), case-insensitively.
     */
    private fun parseType(raw: String): TransactionType? {
        return when (raw.trim().lowercase()) {
            "income" -> TransactionType.INCOME
            "expense" -> TransactionType.EXPENSE
            "credit card", "credit" -> TransactionType.CREDIT
            "transfer" -> TransactionType.TRANSFER
            "investment" -> TransactionType.INVESTMENT
            else -> null
        }
    }

    /**
     * Deterministic dedup hash from the row's content, so re-importing the same
     * CSV skips duplicates. Mirrors the MD5 style of
     * `AddTransactionUseCase.generateManualTransactionHash`.
     */
    private fun generateImportHash(
        dateTime: LocalDateTime,
        merchant: String,
        amount: BigDecimal,
        type: TransactionType,
        currency: String,
        bank: String?,
        account: String?
    ): String {
        val date = dateTime.toLocalDate()
        val time = dateTime.toLocalTime()
        return md5("CSV_v2_${date}T${time}_${merchant}_${amount}_${type}_${currency}_${bankKey(bank)}_${account ?: ""}")
    }

    private fun Array<String>.cell(index: Int?): String? {
        if (index == null || index >= size) return null
        return this[index].trim().takeIf { it.isNotEmpty() }
    }
}

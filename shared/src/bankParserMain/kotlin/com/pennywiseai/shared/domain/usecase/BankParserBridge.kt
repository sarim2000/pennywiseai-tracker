package com.pennywiseai.shared.domain.usecase

import com.pennywiseai.parser.core.AmountFormat
import com.pennywiseai.parser.core.GenericTransactionExtractor
import com.pennywiseai.parser.core.MessageTemplate
import com.pennywiseai.parser.core.MessageTemplates
import com.pennywiseai.parser.core.TeachSelection
import com.pennywiseai.parser.core.TemplateField
import com.pennywiseai.parser.core.TemplatePart
import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.bank.BankParser
import com.pennywiseai.parser.core.bank.BankParserFactory
import com.pennywiseai.parser.core.bank.DubaiFirstParser
import com.pennywiseai.shared.domain.money.MinorUnits
import java.math.RoundingMode

// Compiled into both androidMain and iosMain (see shared/build.gradle.kts):
// java.math is the JDK on Android and parser-core's stand-in on iOS.

private val BODY_WORD = Regex("[A-Za-z][A-Za-z0-9]{2,}")

internal actual fun taughtAmountOptions(body: String): List<TaughtSmsSelection> =
    if (body.length > 2_000) emptyList() else MessageTemplates.tappableSpans(body)
        .filter { it.isNumber }
        .map { TaughtSmsSelection(it.range.first, it.range.last + 1, body.substring(it.range)) }

internal actual fun buildTaughtSmsShape(
    id: String,
    senderKey: String,
    body: String,
    amount: TaughtSmsSelection,
    merchant: String?,
    account: String?,
    type: String,
    currency: String,
    bank: String,
    amountFormat: String?
): TaughtSmsShape? {
    fun selection(raw: String): IntRange? {
        val text = raw.trim()
        val start = body.indexOf(text)
        if (text.isEmpty() || start < 0 || start != body.lastIndexOf(text)) return null
        return start until start + text.length
    }

    val kind = TransactionType.entries.firstOrNull { it.name == type } ?: return null
    val format = amountFormat?.let { name -> AmountFormat.entries.firstOrNull { it.name == name } ?: return null }
    val merchantRange = merchant?.takeIf { it.isNotBlank() }?.let { selection(it) ?: return null }
    val accountRange = account?.takeIf { it.isNotBlank() }?.let { selection(it) ?: return null }
    val template = MessageTemplates.build(
        id, senderKey, body, TeachSelection(amount.start until amount.endExclusive, merchantRange, accountRange),
        kind, currency, bank, format
    ) ?: return null
    return TaughtSmsShape(
        id = template.id, senderKey = template.senderKey, parts = template.parts.map { TaughtSmsPart(it.field.name, it.text) },
        type = template.type.name, currency = template.currency, bankName = template.bankName,
        amountFormat = template.amountFormat?.name, fixedMerchant = template.fixedMerchant
    )
}

internal actual fun matchTaughtSms(
    shapes: List<TaughtSmsShape>, sender: String, body: String, receivedAt: Long
): ParsedBankSms? {
    val readings = shapes.mapNotNull { shape ->
        val type = TransactionType.entries.firstOrNull { it.name == shape.type } ?: return@mapNotNull null
        val template = MessageTemplate(
            shape.id, shape.senderKey, shape.parts.map { TemplatePart(TemplateField.valueOf(it.field), it.text) },
            type, shape.currency, shape.bankName, shape.amountFormat?.let(AmountFormat::valueOf), shape.fixedMerchant
        )
        val parsed = MessageTemplates.match(template, body, sender, receivedAt) ?: return@mapNotNull null
        val digits = MinorUnits.digits(parsed.currency)
        val plain = parsed.amount.toPlainString()
        if (plain.substringAfter('.', "").drop(digits).any { it != '0' } ||
            ImportBankSmsUseCase.toMinor(plain, parsed.currency)?.let { it > 0 } != true
        ) return@mapNotNull null
        ParsedBankSms(
            amount = parsed.amount.setScale(digits, RoundingMode.HALF_UP).toPlainString(),
            type = parsed.type.name,
            merchant = parsed.merchant,
            reference = null,
            accountLast4 = parsed.accountLast4,
            balance = null,
            bankName = parsed.bankName,
            transactionHash = AiSmsValidator.aiTransactionHash(body),
            isFromCard = type.name == "CREDIT",
            currency = parsed.currency,
            accountCurrency = null,
            isMobileWallet = false
        )
    }.distinct()
    return readings.singleOrNull()
}

internal actual fun parseBankSms(sender: String?, body: String, receivedAt: Long): BankParseAttempt {
    // On iOS the "sender" is a constant typed into the Shortcut, not who texted: a Message
    // Contains trigger fires for any text with the phrase, so a bank the body marks or names
    // ("HSBC: …", "… -SBI", "… from Axis Bank") is a better guess than a sender the body never
    // mentions. A sender whose bank the body does name still goes first ("credited to HDFC
    // Bank A/c … from Axis Bank" with HDFCBK). Two banks' automations matching one SMS can
    // still disagree on the bank, but the hash leaves the sender out, so it's saved once.
    val (strong, weak) = guessSenders(body)
    val given = sender?.trim().orEmpty()
    val fromSender = if (given.isEmpty()) emptyList() else BankParserFactory.getParsers(given).map { it to given }
    val senderNamed = fromSender.any { (parser, _) -> strong.any { it.first === parser } }
    return attempt(if (senderNamed) fromSender + strong + weak else strong + fromSender + weak, body, receivedAt)
}

/**
 * Shortcuts' Message trigger hands over the text, not always the sender, so the
 * bank is guessed from the body, in this order:
 *  1. a header or sign-off marker: "HSBC: Dear …", "BOI - Rs …", "… -SBI";
 *  2. a bank named in full, the one named first first: banks name the user's account up
 *     front ("HDFC Bank A/c XX1234 … from Axis Bank");
 *  3. single words, scanned from the end, where Indian banks sign off.
 * 1 and 2 are strong (they outrank a given sender); 3 is the weak fallback.
 * A word near the start is usually the payee ("to INDIAN OIL CORP"), so it comes last.
 * Words like "to"/"from" can't tell the user's bank from the other side
 * ("credited to the HDFC A/c of …" vs "credited to HDFC Bank A/c … from SBI"),
 * so they're not used; the setup guide asks for the Sender to avoid guessing.
 */
private fun guessSenders(body: String): Pair<List<Pair<BankParser, String>>, List<Pair<BankParser, String>>> {
    val markers = (HEADER.find(body)?.groupValues?.get(1)?.let(::listOf).orEmpty() +
        SIGN_OFF.findAll(body.takeLast(40)).map { it.groupValues[1] }.toList().asReversed())
        .map { it.uppercase() }
        .flatMap { word -> BankParserFactory.getParsers(word).map { it to word } }
    val named = BANK_NAME_PATTERNS
        .mapNotNull { (parser, pattern) -> pattern.find(body)?.let { parser to it.range } }
        // Named first first; a name inside a longer one ("Indian Bank" in "South Indian Bank") yields to it.
        .sortedWith(compareBy<Pair<BankParser, IntRange>> { it.second.first }.thenByDescending { it.second.last })
        .map { (parser, _) -> parser to parser.getBankName() }
    val words = BODY_WORD.findAll(body).map { it.value.uppercase() }.toList().asReversed().distinct()
        .flatMap { word -> BankParserFactory.getParsers(word).map { it to word } }
    return (markers + named) to words
}

private val HEADER = Regex("""^\s*([A-Za-z][A-Za-z0-9]{1,14})\s*(?::|-\s)""")
private val SIGN_OFF = Regex("""-\s*([A-Za-z][A-Za-z0-9]{1,14})\b""")

// One word-bounded pattern per registered bank, built once: bank names are constants and
// getAllParsers() returns the same parser instances every time.
private val BANK_NAME_PATTERNS: List<Pair<BankParser, Regex>> by lazy {
    BankParserFactory.getAllParsers().map { parser ->
        parser to Regex("""\b${Regex.escape(parser.getBankName())}\b""", RegexOption.IGNORE_CASE)
    }
}

/** The first parser that reads the body wins; one that throws is skipped, never aborting the rest. */
private fun attempt(candidates: List<Pair<BankParser, String>>, body: String, receivedAt: Long): BankParseAttempt {
    if (candidates.isEmpty()) return BankParseAttempt.NoParser
    for ((parser, sender) in candidates) {
        val parsed = runCatching { parser.parse(body, sender, receivedAt) }.getOrNull() ?: continue
        val sms = runCatching { toParsedBankSms(parser, parsed, body, receivedAt) }.getOrNull() ?: continue
        return BankParseAttempt.Parsed(sms)
    }
    return BankParseAttempt.NoTransaction(candidates.first().first.getBankName())
}

private fun toParsedBankSms(
    parser: BankParser,
    parsed: com.pennywiseai.parser.core.ParsedTransaction,
    body: String,
    receivedAt: Long
): ParsedBankSms {
    // iOS's BigDecimal stops at 16 integer digits; hold the JVM to the same line so both
    // platforms treat such a number as "no amount" (and toMinor can't overflow: one digit
    // fewer for a 3-decimal currency, stored as value × 1000).
    val digits = MinorUnits.digits(parsed.currency)
    require(parsed.amount.toPlainString().substringBefore('.').trimStart('-').length <= 18 - digits) { "Amount too large" }
    // A Shortcut may pass "AX-HDFCBK-S", or nothing (the sender is then guessed from the body);
    // both must dedupe as one SMS, and so must two banks' automations that both match it, so
    // the hash leaves the sender out (Android's formula with an empty sender).
    // A parser's own hash is kept (M-Pesa Tanzania's spans its English and Swahili copies)
    // only when it ignores the sender and the time: JK Bank's can mix in both, and a Shortcut
    // stamps every run with the current time, so it would never dedupe.
    fun ownHash(at: Long) = parser.parse(body, parsed.bankName, at)?.transactionHash?.takeIf { it.isNotBlank() }
    val stableHash = parsed.transactionHash?.takeIf { it.isNotBlank() && it == ownHash(receivedAt) }
        ?.takeIf { it == ownHash(receivedAt + 1) }
        ?: parsed.copy(sender = "").generateTransactionId()
    return ParsedBankSms(
        amount = parsed.amount.setScale(digits, RoundingMode.HALF_UP).toPlainString(),
        type = parsed.type.name,
        merchant = parsed.merchant,
        reference = parsed.reference,
        accountLast4 = parsed.accountLast4,
        // A balance is in the account's currency, which can differ from the spend's.
        balance = parsed.balance
            ?.setScale(MinorUnits.digits(parsed.accountCurrency ?: parsed.currency), RoundingMode.HALF_UP)
            ?.toPlainString(),
        bankName = parsed.bankName,
        transactionHash = stableHash,
        isFromCard = parsed.isFromCard,
        currency = parsed.currency,
        accountCurrency = parsed.accountCurrency,
        isMobileWallet = parsed.isMobileWallet,
        // This parser sets creditLimit exclusively from its labelled card "Available Balance".
        // The generic parser's bare "Limit" fallback is too ambiguous for an observation.
        reportedAvailableCredit = if (parser is DubaiFirstParser) parsed.creditLimit?.toPlainString() else null
    )
}

internal actual fun looksLikeTransaction(sender: String?, bankName: String, body: String): Boolean =
    genericRead(sender, bankName, body) != null

internal actual fun readUnrecognizedSms(sender: String?, body: String, receivedAt: Long): UnrecognizedSmsReading =
    when (val attempt = parseBankSms(sender, body, receivedAt)) {
        // A parser added since the text arrived may read it now.
        is BankParseAttempt.Parsed -> attempt.sms.takeIf { it.type != "BALANCE_UPDATE" }?.let { sms ->
            UnrecognizedSmsReading(
                bankName = sms.bankName,
                amountMinor = MinorUnits.fromPlain(sms.amount, sms.currency),
                currency = sms.currency,
                transactionType = sms.type,
                merchantName = sms.merchant?.let(ImportBankSmsUseCase::normalizeMerchantName),
                accountLast4 = sms.accountLast4
            )
        } ?: UnrecognizedSmsReading(bankName = attempt.sms.bankName)
        is BankParseAttempt.NoTransaction -> genericReading(sender, attempt.bankName, body)
        BankParseAttempt.NoParser -> genericReading(sender, null, body)
    }

private fun genericReading(sender: String?, bankName: String?, body: String): UnrecognizedSmsReading {
    val read = genericRead(sender, bankName, body) ?: return UnrecognizedSmsReading(bankName = bankName)
    val currency = sameSignCurrency(read.currency, bankName, body)
    return UnrecognizedSmsReading(
        bankName = bankName,
        amountMinor = MinorUnits.fromPlain(
            read.amount.setScale(MinorUnits.digits(currency), RoundingMode.HALF_UP).toPlainString(),
            currency
        ),
        currency = currency,
        transactionType = read.type.name,
        merchantName = read.merchant?.let(ImportBankSmsUseCase::normalizeMerchantName),
        accountLast4 = read.accountLast4
    )
}

/**
 * The extractor reads a bare "Rs" as INR and "$" as USD. A bank that keeps its accounts in
 * another rupee or dollar (a Nepali bank's "Rs 500") means its own, unless the text spells
 * the code out ("INR500", "usd") or uses a sign only one currency has ("₹").
 */
private fun sameSignCurrency(read: String, bankName: String?, body: String): String {
    val own = bankName?.let { BankParserFactory.getParserByName(it) }?.getCurrency() ?: return read
    val shareSign = SAME_SIGN[read]?.contains(own) == true
    val spelledOut = Regex("""(?<![A-Za-z])$read(?![A-Za-z])""", RegexOption.IGNORE_CASE).containsMatchIn(body)
    return if (shareSign && !spelledOut && !(read == "INR" && '₹' in body)) own else read
}

private val SAME_SIGN = mapOf(
    "INR" to setOf("NPR", "PKR", "LKR", "MUR", "SCR"),
    "USD" to setOf("CAD", "AUD", "NZD", "SGD", "HKD", "MXN", "COP", "CLP", "ARS")
)

/** The extractor's sender only rules out a person's number; a Shortcut may give none, so the bank stands in. */
private fun genericRead(sender: String?, bankName: String?, body: String) = runCatching {
    GenericTransactionExtractor.extract(sender?.trim()?.takeIf { it.isNotEmpty() } ?: bankName.orEmpty(), body)
}.getOrNull()?.transaction

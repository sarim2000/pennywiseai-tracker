package com.pennywiseai.shared.domain.usecase

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Stored with the same wire names as Android's taught message shapes. */
@Serializable
internal data class TaughtSmsShape(
    val version: Int = 1,
    val id: String = "",
    @SerialName("sender_key") val senderKey: String = "",
    val parts: List<TaughtSmsPart> = emptyList(),
    val type: String = "",
    val currency: String = "",
    @SerialName("bank_name") val bankName: String = "",
    @SerialName("amount_format") val amountFormat: String? = null,
    @SerialName("fixed_merchant") val fixedMerchant: String? = null
)

@Serializable
internal data class TaughtSmsPart(val field: String = "", val text: String = "")

data class TaughtSmsTemplateSummary(val id: String, val bankName: String, val sender: String, val type: String, val currency: String)
data class TaughtSmsSelection(val start: Int, val endExclusive: Int, val text: String)

/** Builds and matches on-device drafts. Matching a taught shape never authorizes a background write. */
object TaughtBankSms {
    private const val MAX_CATALOG = 512 * 1024
    private const val MAX_TEMPLATES = 100
    private val json = Json { ignoreUnknownKeys = true }
    private val prefix = Regex("^[A-Z0-9]{2}-")
    private val suffix = Regex("-[A-Z]$")
    private val senderPattern = Regex("^[A-Z0-9+_.-]{2,32}$")
    private val fields = setOf("LITERAL", "AMOUNT", "MERCHANT", "ACCOUNT", "NUMBER", "TOKEN", "DATE_WORD")

    fun amountOptions(body: String): List<TaughtSmsSelection> = taughtAmountOptions(body)

    fun catalog(raw: String): List<TaughtSmsTemplateSummary> = decoded(raw).map {
        TaughtSmsTemplateSummary(it.id, it.bankName, it.senderKey, it.type, it.currency)
    }

    fun save(
        raw: String,
        id: String,
        sender: String,
        body: String,
        amount: TaughtSmsSelection,
        merchant: String?,
        account: String?,
        type: String,
        currency: String,
        bank: String,
        amountFormat: String?
    ): String? {
        val key = senderKey(sender) ?: return null
        val bankName = bank.trim()
        val ownCurrency = currency.trim().uppercase()
        if (!validIdentity(id, key, ownCurrency, bankName, type) || !amountOptions(body).contains(amount)) return null
        val current = decoded(raw).filterNot { it.id == id }
        if (current.size >= MAX_TEMPLATES) return null
        val shape = buildTaughtSmsShape(id, key, body, amount, merchant, account, type, ownCurrency, bankName, amountFormat)
            ?: return null
        if (matchTaughtSms(listOf(shape), sender, body, 0) == null) return null
        return json.encodeToString(current + shape).takeIf { it.length <= MAX_CATALOG }
    }

    fun delete(raw: String, id: String): String = json.encodeToString(decoded(raw).filterNot { it.id == id })

    fun validatedCatalog(raw: String): String = json.encodeToString(decoded(raw))

    fun addFromAndroid(local: String, android: String): String {
        val current = decoded(local)
        val keys = current.mapTo(mutableSetOf()) { it.id }
        return json.encodeToString((current + decoded(android).filter { keys.add(it.id) }).take(MAX_TEMPLATES))
            .takeIf { it.length <= MAX_CATALOG } ?: json.encodeToString(current)
    }

    fun preview(catalog: String, sender: String?, body: String, receivedAt: Long): BankSmsPreview? =
        match(catalog, sender, body, receivedAt)?.let { parsed ->
            val amount = ImportBankSmsUseCase.toMinor(parsed.amount, parsed.currency) ?: return null
            BankSmsPreview(parsed.bankName, parsed.type, amount, parsed.currency, parsed.merchant)
        }

    internal fun match(catalog: String, sender: String?, body: String, receivedAt: Long): ParsedBankSms? {
        val source = sender ?: return null
        val key = senderKey(source) ?: return null
        return matchTaughtSms(decoded(catalog).filter { it.senderKey == key }, source, body, receivedAt)
    }

    private fun decoded(raw: String): List<TaughtSmsShape> {
        if (raw.isBlank() || raw.length > MAX_CATALOG) return emptyList()
        return runCatching { json.decodeFromString<List<TaughtSmsShape>>(raw) }.getOrDefault(emptyList())
            .asSequence().filter { shape ->
                shape.version == 1 && validIdentity(shape.id, shape.senderKey, shape.currency, shape.bankName, shape.type) &&
                    shape.parts.size in 2..256 && shape.parts.count { it.field == "AMOUNT" } == 1 &&
                    shape.parts.all { it.field in fields && it.text.length <= 2_000 } &&
                    shape.parts.filter { it.field == "LITERAL" }.any { it.text.any(Char::isLetter) } &&
                    shape.amountFormat in setOf(null, "DOT_DECIMAL", "COMMA_DECIMAL") &&
                    (shape.fixedMerchant?.length ?: 0) <= 60
            }.distinctBy { it.id }.take(MAX_TEMPLATES).toList()
    }

    private fun senderKey(sender: String): String? =
        sender.trim().uppercase().replace(prefix, "").replace(suffix, "").takeIf { senderPattern.matches(it) }

    private fun validIdentity(id: String, key: String, currency: String, bank: String, type: String): Boolean =
        id.isNotBlank() && id.length <= 64 && senderPattern.matches(key) && bank.isNotBlank() && bank.length <= 80 &&
            currency.length == 3 && currency.all { it in 'A'..'Z' } && type in setOf("EXPENSE", "INCOME", "CREDIT")
}

internal expect fun taughtAmountOptions(body: String): List<TaughtSmsSelection>

internal expect fun buildTaughtSmsShape(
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
): TaughtSmsShape?

internal expect fun matchTaughtSms(
    shapes: List<TaughtSmsShape>, sender: String, body: String, receivedAt: Long
): ParsedBankSms?

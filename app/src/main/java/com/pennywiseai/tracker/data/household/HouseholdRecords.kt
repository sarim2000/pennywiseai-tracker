package com.pennywiseai.tracker.data.household

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Base64

/*
 * The records inside an encrypted batch (docs/household-protocol.md, "Envelopes").
 * Each carries its writer's signature over its canonical bytes, so a full catch-up
 * can relay it unchanged. In the JSON, byte fields are base64url without padding
 * and an absent optional field is "".
 */

/** Anything inside a records batch. */
sealed interface BatchRecord

/** A record carrying its writer's signature, so a full catch-up can relay it unchanged. */
sealed interface HouseholdRecord : BatchRecord {
    /** The member whose signature it carries and who alone may write it outside a catch-up. */
    val writer: String
    val sig: String
    fun signedBytes(householdId: String): ByteArray
}

internal fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

internal fun unb64(s: String): ByteArray = try {
    Base64.getUrlDecoder().decode(s)
} catch (e: IllegalArgumentException) {
    reject("bad base64")
}

/** A shared expense revision. Owner-only: only [author] writes it; a delete is a [tombstone] revision. */
@Serializable
data class EntryRecord(
    val uid: String,
    val author: String,
    val revision: Long,
    val tombstone: Boolean = false,
    /** `BigDecimal.toPlainString()`, always with [currency]. */
    val amount: String,
    val currency: String,
    val merchant: String = "",
    /** `household_category` uid. */
    val category: String = "",
    @SerialName("occurred_at") val occurredAt: Long,
    @SerialName("paid_by") val paidBy: String = "",
    @SerialName("split_rule") val splitRule: String = "",
    /** [JointFingerprint], or "" when the entry isn't from a joint account. */
    val fingerprint: String = "",
    override val sig: String = ""
) : HouseholdRecord {
    override val writer get() = author
    override fun signedBytes(householdId: String) = canonical {
        tag("entry").str(householdId).str(uid).str(author).u64(revision).bool(tombstone)
        str(amount).str(currency).str(merchant).str(category).u64(occurredAt).str(paidBy).str(splitRule).str(fingerprint)
    }
    fun signed(householdId: String, keys: HouseholdDeviceKeys) = copy(sig = b64(keys.sign(signedBytes(householdId))))
}

/** Household-owned: highest (lamport, edited_by) wins. */
@Serializable
data class CategoryRecord(
    val uid: String,
    val name: String,
    val lamport: Long,
    @SerialName("edited_by") val editedBy: String,
    val tombstone: Boolean = false,
    override val sig: String = ""
) : HouseholdRecord {
    override val writer get() = editedBy
    override fun signedBytes(householdId: String) =
        canonical { tag("category").str(householdId).str(uid).str(name).u64(lamport).str(editedBy).bool(tombstone) }
    fun signed(householdId: String, keys: HouseholdDeviceKeys) = copy(sig = b64(keys.sign(signedBytes(householdId))))
}

/**
 * Household-owned monthly limit for one category in one currency: highest (lamport, edited_by) wins.
 * The uid is [HouseholdCategories.budgetUid] of the two, so there is one line per category and currency.
 */
@Serializable
data class BudgetRecord(
    val uid: String,
    /** `household_category` uid. */
    val category: String,
    val currency: String,
    /** `BigDecimal.toPlainString()` of the month's limit, always with [currency]. */
    val amount: String,
    val lamport: Long,
    @SerialName("edited_by") val editedBy: String,
    val tombstone: Boolean = false,
    override val sig: String = ""
) : HouseholdRecord {
    override val writer get() = editedBy
    override fun signedBytes(householdId: String) = canonical {
        tag("budget").str(householdId).str(uid).str(category).str(currency).str(amount).u64(lamport).str(editedBy).bool(tombstone)
    }
    fun signed(householdId: String, keys: HouseholdDeviceKeys) = copy(sig = b64(keys.sign(signedBytes(householdId))))
}

/**
 * Household-owned shared bill: highest (lamport, edited_by) wins, so a reassign or an end made offline
 * settles the same way on every phone. Due on [firstDue] (ISO date) and every [everyMonths] months after.
 */
@Serializable
data class BillRecord(
    val uid: String,
    val name: String,
    /** `BigDecimal.toPlainString()` with [currency], or "" when the amount varies. */
    val amount: String = "",
    val currency: String,
    @SerialName("first_due") val firstDue: String,
    @SerialName("every_months") val everyMonths: Int = 1,
    val assignee: String,
    val lamport: Long,
    @SerialName("edited_by") val editedBy: String,
    val tombstone: Boolean = false,
    override val sig: String = ""
) : HouseholdRecord {
    override val writer get() = editedBy
    override fun signedBytes(householdId: String) = canonical {
        tag("bill").str(householdId).str(uid).str(name).str(amount).str(currency).str(firstDue).u32(everyMonths).str(assignee)
        u64(lamport).str(editedBy).bool(tombstone)
    }
    fun signed(householdId: String, keys: HouseholdDeviceKeys) = copy(sig = b64(keys.sign(signedBytes(householdId))))
}

/**
 * An append-only event keyed by its occurrence ([uid] = `bill:{bill uid}:{due date}`, `settle:{from}:{to}:{nonce}`,
 * `goal:{goal uid}:{nonce}` or `reversal:{event uid}`). Any member writes one; of two for one occurrence the earliest
 * [at] wins everywhere. An amount only, never transaction details.
 */
@Serializable
data class EventRecord(
    val uid: String,
    val kind: String,
    val author: String,
    val skipped: Boolean = false,
    /** `BigDecimal.toPlainString()` with [currency], or "" for a skip or a bill whose amount varies. */
    val amount: String = "",
    val currency: String = "",
    val at: Long,
    override val sig: String = "",
    /** A contribution made in another currency: what was put in, with [originalCurrency]; [amount] is it converted. */
    @SerialName("original_amount") val originalAmount: String = "",
    @SerialName("original_currency") val originalCurrency: String = ""
) : HouseholdRecord {
    override val writer get() = author

    /** Carries an original amount, which builds before goals can't check: it travels as a type they skip. */
    val converted get() = originalAmount.isNotEmpty() || originalCurrency.isNotEmpty()

    override fun signedBytes(householdId: String) = canonical {
        tag("event").str(householdId).str(uid).str(kind).str(author).bool(skipped).str(amount).str(currency).u64(at)
        // Only when set, so every event signed before goals still verifies.
        if (converted) str(originalAmount).str(originalCurrency)
    }
    fun signed(householdId: String, keys: HouseholdDeviceKeys) = copy(sig = b64(keys.sign(signedBytes(householdId))))
}

/** Household-owned shared goal: highest (lamport, edited_by) wins. A [target] in [currency], by an optional [deadline]. */
@Serializable
data class GoalRecord(
    val uid: String,
    val name: String,
    /** `BigDecimal.toPlainString()` of the target, always with [currency]. */
    val amount: String,
    val currency: String,
    /** ISO date, or "" for none. */
    val deadline: String = "",
    val lamport: Long,
    @SerialName("edited_by") val editedBy: String,
    val tombstone: Boolean = false,
    override val sig: String = ""
) : HouseholdRecord {
    override val writer get() = editedBy
    override fun signedBytes(householdId: String) = canonical {
        tag("goal").str(householdId).str(uid).str(name).str(amount).str(currency).str(deadline).u64(lamport).str(editedBy).bool(tombstone)
    }
    fun signed(householdId: String, keys: HouseholdDeviceKeys) = copy(sig = b64(keys.sign(signedBytes(householdId))))
}

/** Household-owned name and default split; the time zone is fixed by the creator's first one. */
@Serializable
data class HouseholdNameRecord(
    val name: String,
    @SerialName("time_zone") val timeZone: String,
    val lamport: Long,
    @SerialName("edited_by") val editedBy: String,
    /** How we split what either of us pays: `{member uid}:{percent}` that member bears, or "" for half each. */
    val split: String = "",
    override val sig: String = ""
) : HouseholdRecord {
    override val writer get() = editedBy
    override fun signedBytes(householdId: String) =
        canonical {
            tag("household").str(householdId).str(name).str(timeZone).u64(lamport).str(editedBy)
            // Only when set, so a name signed before the split existed still verifies.
            if (split.isNotEmpty()) str(split)
        }
    fun signed(householdId: String, keys: HouseholdDeviceKeys) = copy(sig = b64(keys.sign(signedBytes(householdId))))
}

/** A member's own display name. Owner-only; the first revision is 1. */
@Serializable
data class ProfileRecord(
    @SerialName("member_uid") val memberUid: String,
    @SerialName("display_name") val displayName: String,
    val revision: Long,
    override val sig: String = ""
) : HouseholdRecord {
    override val writer get() = memberUid
    override fun signedBytes(householdId: String) =
        canonical { tag("profile").str(householdId).str(memberUid).str(displayName).u64(revision) }
    fun signed(householdId: String, keys: HouseholdDeviceKeys) = copy(sig = b64(keys.sign(signedBytes(householdId))))
}

/** "Send me everything": a phone that was re-paired or offline past expiry asks for a full catch-up. */
@Serializable
data class CatchupRequest(@SerialName("request_id") val requestId: String) : BatchRecord

/**
 * One part of a full catch-up for the member [forMember], sent by an answering
 * peer. Unsigned itself (the envelope signature covers it); every record inside
 * carries its own writer's signature and is checked against it.
 */
data class SnapshotPart(
    val requestId: String,
    val snapshotId: String,
    val forMember: String,
    val part: Int,
    val of: Int,
    val records: List<HouseholdRecord>
) : BatchRecord

internal object RecordsJson {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun encode(records: List<BatchRecord>): ByteArray =
        JsonObject(mapOf("v" to JsonPrimitive(1), "records" to JsonArray(records.map(::encodeOne)))).toString().toByteArray(Charsets.UTF_8)

    private fun encodeOne(r: BatchRecord): JsonObject {
        val (type, obj) = when (r) {
            is EntryRecord -> "entry" to json.encodeToJsonElement(r)
            is CategoryRecord -> "category" to json.encodeToJsonElement(r)
            is BudgetRecord -> "budget" to json.encodeToJsonElement(r)
            is BillRecord -> "bill" to json.encodeToJsonElement(r)
            is EventRecord -> (if (r.converted) "event_fx" else "event") to json.encodeToJsonElement(r)
            is GoalRecord -> "goal" to json.encodeToJsonElement(r)
            // With a split it signs bytes older builds can't check: a type they skip, so it can't sink the rest of a batch.
            is HouseholdNameRecord -> (if (r.split.isEmpty()) "household" else "household_split") to json.encodeToJsonElement(r)
            is ProfileRecord -> "member_profile" to json.encodeToJsonElement(r)
            is CatchupRequest -> "catchup_request" to json.encodeToJsonElement(r)
            is SnapshotPart -> "snapshot_part" to JsonObject(
                mapOf(
                    "request_id" to JsonPrimitive(r.requestId),
                    "snapshot_id" to JsonPrimitive(r.snapshotId),
                    "for" to JsonPrimitive(r.forMember),
                    "part" to JsonPrimitive(r.part),
                    "of" to JsonPrimitive(r.of),
                    "records" to JsonArray(r.records.map(::encodeOne))
                )
            )
        }
        return JsonObject(obj.jsonObject + ("type" to JsonPrimitive(type)))
    }

    /** Unknown record types and fields are skipped, so later layers can add their own. */
    fun decode(bytes: ByteArray): List<BatchRecord> = try {
        val root = json.parseToJsonElement(String(bytes, Charsets.UTF_8)).jsonObject
        if (root["v"]?.jsonPrimitive?.int != 1) reject("unknown records version")
        (root["records"] ?: reject("no records")).jsonArray.mapNotNull { decodeOne(it.jsonObject, nested = false) }
    } catch (e: IllegalArgumentException) { // kotlinx.serialization's errors are IllegalArgumentExceptions
        reject("bad records json")
    }

    private fun decodeOne(obj: JsonObject, nested: Boolean): BatchRecord? = when (obj["type"]?.jsonPrimitive?.contentOrNull) {
        "entry" -> json.decodeFromJsonElement<EntryRecord>(obj)
        "category" -> json.decodeFromJsonElement<CategoryRecord>(obj)
        "budget" -> json.decodeFromJsonElement<BudgetRecord>(obj)
        "bill" -> json.decodeFromJsonElement<BillRecord>(obj)
        "event", "event_fx" -> json.decodeFromJsonElement<EventRecord>(obj)
        "goal" -> json.decodeFromJsonElement<GoalRecord>(obj)
        "household", "household_split" -> json.decodeFromJsonElement<HouseholdNameRecord>(obj)
        "member_profile" -> json.decodeFromJsonElement<ProfileRecord>(obj)
        // Only signed records may sit inside a snapshot.
        "catchup_request" -> if (nested) null else json.decodeFromJsonElement<CatchupRequest>(obj).also {
            if (it.requestId.length !in 1..64) reject("bad catch-up request id")
        }
        "snapshot_part" -> if (nested) null else SnapshotPart(
            requestId = obj.string("request_id"),
            snapshotId = obj.string("snapshot_id"),
            forMember = obj.string("for"),
            part = obj["part"]?.jsonPrimitive?.int ?: reject("no part"),
            of = obj["of"]?.jsonPrimitive?.int ?: reject("no part count"),
            records = (obj["records"] ?: reject("no records")).jsonArray.mapNotNull { decodeOne(it.jsonObject, nested = true) as HouseholdRecord? }
        ).also { if (it.of <= 0 || it.part !in 0 until it.of) reject("bad snapshot part range") }
        else -> null
    }

    private fun JsonObject.string(key: String) = this[key]?.jsonPrimitive?.contentOrNull ?: reject("no $key")
}

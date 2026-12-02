package com.pennywiseai.tracker.data.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

/*
 * Household tables (M1). The wire format they mirror is docs/household-protocol.md.
 *
 * None of these are @Serializable and none may enter the JSON backup: a backup is
 * plaintext people keep in Drive, and a restore must never quietly rejoin a
 * household (`HouseholdBackupExclusionTest`). Times are UTC epoch millis because
 * they travel between phones in different zones. Leaving keeps these rows (my
 * member row gets left_at); deleting the household row, which cascades to
 * everything else, is only the explicit "delete household" action.
 */

/** A household this phone belongs to. One active at most in V1; one I left stays readable. */
@Entity(tableName = "household")
data class HouseholdEntity(
    /** Random id chosen at pairing; also the mailbox id. */
    @PrimaryKey val id: String,
    val name: String,
    /** Winning version of [name]: highest (lamport, editor uid) wins. */
    @ColumnInfo(name = "name_lamport") val nameLamport: Long = 0,
    @ColumnInfo(name = "name_edited_by") val nameEditedBy: String? = null,
    /** The winning `household` record's signature by its editor, kept so a full catch-up can relay it. */
    @ColumnInfo(name = "name_signature") val nameSignature: ByteArray? = null,
    @ColumnInfo(name = "my_member_uid") val myMemberUid: String,
    /** My own sharing mode. Never published: each person's mode is theirs. */
    @ColumnInfo(name = "sharing_mode") val sharingMode: HouseholdSharingMode = HouseholdSharingMode.SELECTED,
    /** Current epoch number; the epoch key itself is unwrapped from the membership log on demand. */
    val epoch: Long,
    /** IANA zone id fixed at creation; household months follow it. */
    @ColumnInfo(name = "time_zone") val timeZone: String,
    /** The creator's first signed household record survives later name and split changes. */
    @ColumnInfo(name = "creation_record") val creationRecord: String? = null,
    /** Last mailbox cursor this phone has fetched past. */
    @ColumnInfo(name = "mailbox_cursor") val mailboxCursor: String? = null,
    @ColumnInfo(name = "last_sent_at") val lastSentAt: Long? = null,
    /** Last complete fetch (nothing more to page). A gap of 44+ days means batches may have expired. */
    @ColumnInfo(name = "last_received_at") val lastReceivedAt: Long? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    /** Why syncing stopped; null while it runs. Only a re-pair starts it again. */
    @ColumnInfo(name = "sync_stopped") val syncStopped: HouseholdSyncStop? = null,
    /** This device's mailbox bearer token, sealed under a Keystore key; never in a backup or a transfer. */
    @ColumnInfo(name = "mailbox_token") val mailboxToken: String? = null,
    /** An open full catch-up request, re-sent on each sync until one snapshot for it is applied. */
    @ColumnInfo(name = "catchup_request_id") val catchupRequestId: String? = null,
    /** `snapshot_id:next part` of the snapshot being applied for [catchupRequestId]. */
    @ColumnInfo(name = "catchup_progress") val catchupProgress: String? = null,
    /**
     * How we split what either of us pays (v78), household-owned with [name]: `{member uid}:{percent}`, the
     * share that member bears; null is half each. New entries take it when published; old ones keep theirs.
     */
    @ColumnInfo(name = "default_split") val defaultSplit: String? = null
)

@Entity(
    tableName = "household_member",
    primaryKeys = ["household_id", "uid"],
    foreignKeys = [ForeignKey(entity = HouseholdEntity::class, parentColumns = ["id"], childColumns = ["household_id"], onDelete = ForeignKey.CASCADE)]
)
data class HouseholdMemberEntity(
    @ColumnInfo(name = "household_id") val householdId: String,
    /** One per device identity. A replacement phone joins under a new uid; the lost one is retired (left_at). */
    val uid: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    /** Revision of the last applied member_profile record: 0 means none yet, the first one is 1. */
    @ColumnInfo(name = "profile_revision") val profileRevision: Long = 0,
    /** That record's signature by the member, kept so a full catch-up can relay it. */
    @ColumnInfo(name = "profile_signature") val profileSignature: ByteArray? = null,
    val role: HouseholdRole = HouseholdRole.ADULT,
    /** Pinned P-256 public keys, uncompressed SEC1 (65 bytes). Changed only by a membership log entry. */
    @ColumnInfo(name = "signing_key") val signingKey: ByteArray,
    @ColumnInfo(name = "agreement_key") val agreementKey: ByteArray,
    @ColumnInfo(name = "joined_at") val joinedAt: Long,
    @ColumnInfo(name = "left_at") val leftAt: Long? = null
)

/** One signed, append-only membership log entry, stored exactly as received. */
@Entity(
    tableName = "household_membership_log",
    foreignKeys = [ForeignKey(entity = HouseholdEntity::class, parentColumns = ["id"], childColumns = ["household_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["household_id", "seq"], unique = true)]
)
data class HouseholdMembershipLogEntity(
    /** Lowercase hex SHA-256 of [body]. */
    @PrimaryKey val hash: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val seq: Long,
    /** Null only for the genesis entry. */
    @ColumnInfo(name = "prev_hash") val prevHash: String?,
    val kind: HouseholdMembershipKind,
    @ColumnInfo(name = "subject_member_uid") val subjectMemberUid: String,
    val epoch: Long,
    /** Canonical bytes, the thing that is hashed and signed. */
    val body: ByteArray,
    /** Signature list in the protocol encoding: u32(count), then str(uid) || u8(key) || bytes(der) each. */
    val signatures: ByteArray
)

/**
 * A shared expense, mine or a partner's. Owner-only: only [authorMemberUid]
 * publishes a higher [revision]; a delete is a tombstone revision.
 */
@Entity(
    tableName = "household_entry",
    foreignKeys = [
        ForeignKey(entity = HouseholdEntity::class, parentColumns = ["id"], childColumns = ["household_id"], onDelete = ForeignKey.CASCADE),
        // A deleted or restored-over transaction must not leave a link pointing at a reused id.
        ForeignKey(entity = TransactionEntity::class, parentColumns = ["id"], childColumns = ["origin_transaction_id"], onDelete = ForeignKey.SET_NULL)
    ],
    indices = [Index("household_id"), Index("origin_transaction_id")]
)
data class HouseholdEntryEntity(
    @PrimaryKey val uid: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    @ColumnInfo(name = "author_member_uid") val authorMemberUid: String,
    /** Bumped before a dispatch so a retry can supersede an earlier ambiguous write. */
    val revision: Long,
    val tombstone: Boolean = false,
    /** Positive spend; a linked refund is negative. Always read with [currency]. */
    val amount: BigDecimal,
    val currency: String,
    val merchant: String,
    @ColumnInfo(name = "household_category_uid") val householdCategoryUid: String? = null,
    @ColumnInfo(name = "occurred_at") val occurredAt: Long,
    /** Who paid; null is the author. */
    @ColumnInfo(name = "paid_by_member_uid") val paidByMemberUid: String? = null,
    /** The payer's share in percent ("60"), "joint" for joint money (no one owes), null for half each. */
    @ColumnInfo(name = "split_rule") val splitRule: String? = null,
    /** Suggested-duplicate check for joint accounts; key and input are defined with the joint-account rules. */
    @ColumnInfo(name = "joint_fingerprint") val jointFingerprint: String? = null,
    /** Author's signature over the entry's canonical bytes, kept so a full catch-up can relay it. */
    val signature: ByteArray? = null,
    /** Local-only: my transaction this entry came from. Never published, never overwritten by an apply. */
    @ColumnInfo(name = "origin_transaction_id") val originTransactionId: Long? = null,
    /** The exact signed record last acknowledged by the mailbox, independent of the editable draft. */
    @ColumnInfo(name = "released_record") val releasedRecord: String? = null,
    /** An earlier PUT had an unknown outcome. A later deletion still needs a redacted tombstone. */
    @ColumnInfo(name = "possibly_released", defaultValue = "0") val possiblyReleased: Boolean = false,
    /** Local-only: a charge I added on the Household screen, with no transaction behind it ("Add a missing charge"). */
    @ColumnInfo(name = "manual", defaultValue = "0") val manual: Boolean = false,
    /** Local-only (v78): when this phone last saw its amount, currency, payer or split change, for "changed after settling". */
    @ColumnInfo(name = "edited_at") val editedAt: Long? = null
)

/** Household-owned: any adult edits it; highest (lamport, editor uid) wins. */
@Entity(
    tableName = "household_category",
    foreignKeys = [ForeignKey(entity = HouseholdEntity::class, parentColumns = ["id"], childColumns = ["household_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("household_id")]
)
data class HouseholdCategoryEntity(
    @PrimaryKey val uid: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val name: String,
    val lamport: Long,
    @ColumnInfo(name = "edited_by_member_uid") val editedByMemberUid: String,
    val tombstone: Boolean = false,
    /** Editor's signature over the record, kept so a full catch-up can relay it. */
    val signature: ByteArray? = null
)

/**
 * Household-owned monthly limit for one household category in one currency. Any
 * adult edits it; highest (lamport, editor uid) wins, and [editedByMemberUid] is
 * shown as who set it. The uid is derived from category and currency
 * (`HouseholdCategories.budgetUid`), so two phones setting the same line write one row.
 */
@Entity(
    tableName = "household_budget",
    foreignKeys = [ForeignKey(entity = HouseholdEntity::class, parentColumns = ["id"], childColumns = ["household_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("household_id")]
)
data class HouseholdBudgetEntity(
    @PrimaryKey val uid: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    @ColumnInfo(name = "category_uid") val categoryUid: String,
    val currency: String,
    /** The month's limit, always read with [currency]. */
    val amount: BigDecimal,
    val lamport: Long,
    @ColumnInfo(name = "edited_by_member_uid") val editedByMemberUid: String,
    val tombstone: Boolean = false,
    /** Editor's signature, set once the mailbox took it, so a full catch-up can relay it. */
    val signature: ByteArray? = null
)

/**
 * A shared bill (rent, school fees, a utility). Household-owned: any adult edits,
 * reassigns or ends it; highest (lamport, editor uid) wins. Due on [firstDue] and
 * every [everyMonths] months after it (a day past the month's end falls on its
 * last day). Only the [assigneeMemberUid]'s phone reminds about it.
 */
@Entity(
    tableName = "household_bill",
    foreignKeys = [ForeignKey(entity = HouseholdEntity::class, parentColumns = ["id"], childColumns = ["household_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("household_id")]
)
data class HouseholdBillEntity(
    @PrimaryKey val uid: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val name: String,
    /** Null for a bill whose amount varies; otherwise always read with [currency]. */
    val amount: BigDecimal? = null,
    val currency: String,
    @ColumnInfo(name = "first_due") val firstDue: LocalDate,
    @ColumnInfo(name = "every_months") val everyMonths: Int = 1,
    @ColumnInfo(name = "assignee_member_uid") val assigneeMemberUid: String,
    val lamport: Long,
    @ColumnInfo(name = "edited_by_member_uid") val editedByMemberUid: String,
    /** Ended: no more occurrences; what was paid stays. */
    val tombstone: Boolean = false,
    /** Editor's signature, set once the mailbox took it, so a full catch-up can relay it. */
    val signature: ByteArray? = null
)

/**
 * An append-only household event, keyed by the occurrence it settles
 * (`bill:{bill uid}:{due date}`, `settle:{from}:{to}:{nonce}`, `goal:{goal uid}:{nonce}`, `reversal:{event uid}`), so
 * two phones marking one occurrence converge on one row: the earliest mark wins. Carries an
 * amount only, never transaction details.
 */
@Entity(
    tableName = "household_event",
    foreignKeys = [ForeignKey(entity = HouseholdEntity::class, parentColumns = ["id"], childColumns = ["household_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("household_id")]
)
data class HouseholdEventEntity(
    @PrimaryKey val uid: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val kind: HouseholdEventKind,
    @ColumnInfo(name = "author_member_uid") val authorMemberUid: String,
    /** "Skip this time": the occurrence is settled without a payment. */
    val skipped: Boolean = false,
    /** What was paid, with [currency]; null when skipped or the bill's amount varies. */
    val amount: BigDecimal? = null,
    val currency: String? = null,
    /** When it was marked, UTC epoch millis. */
    val at: Long,
    /** Author's signature, set once the mailbox took it, so a full catch-up can relay it. */
    val signature: ByteArray? = null,
    /**
     * A goal contribution made in another currency (v79): what was put in, with [originalCurrency]. [amount]
     * is then that converted into the goal's currency by the contributing phone, frozen so every phone agrees.
     */
    @ColumnInfo(name = "original_amount") val originalAmount: BigDecimal? = null,
    @ColumnInfo(name = "original_currency") val originalCurrency: String? = null
)

/**
 * A shared goal (an emergency fund, Umrah, school fees): [target] in one currency, by an optional
 * [deadline]. Household-owned like a bill: any adult edits or ends it; highest (lamport, editor uid)
 * wins. What's saved is the sum of its CONTRIBUTION events in [currency]. Separate from budgets
 * (docs/adr/0001-goals-are-separate-from-budgets.md).
 */
@Entity(
    tableName = "household_goal",
    foreignKeys = [ForeignKey(entity = HouseholdEntity::class, parentColumns = ["id"], childColumns = ["household_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("household_id")]
)
data class HouseholdGoalEntity(
    @PrimaryKey val uid: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val name: String,
    /** Always read with [currency]. */
    val target: BigDecimal,
    val currency: String,
    val deadline: LocalDate? = null,
    val lamport: Long,
    @ColumnInfo(name = "edited_by_member_uid") val editedByMemberUid: String,
    /** Removed: no longer shown; its contributions stay. */
    val tombstone: Boolean = false,
    /** Editor's signature, set once the mailbox took it, so a full catch-up can relay it. */
    val signature: ByteArray? = null
)

/**
 * My Mine/Ours choice for one of my transactions, over its account's setting.
 * Local only: never published, never backed up, gone with the household.
 */
@Entity(
    tableName = "household_choice",
    foreignKeys = [
        ForeignKey(entity = TransactionEntity::class, parentColumns = ["id"], childColumns = ["transaction_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = HouseholdEntity::class, parentColumns = ["id"], childColumns = ["household_id"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("household_id")]
)
data class HouseholdChoiceEntity(
    @PrimaryKey @ColumnInfo(name = "transaction_id") val transactionId: Long,
    @ColumnInfo(name = "household_id") val householdId: String,
    val ours: Boolean
)

/**
 * Which household category one of my local categories feeds, when it isn't the
 * one of the same name (e.g. my "Grocery" into our "Groceries"). Local only.
 */
@Entity(
    tableName = "household_category_map",
    foreignKeys = [ForeignKey(entity = HouseholdCategoryEntity::class, parentColumns = ["uid"], childColumns = ["household_category_uid"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("household_category_uid")]
)
data class HouseholdCategoryMapEntity(
    @PrimaryKey @ColumnInfo(name = "local_category") val localCategory: String,
    @ColumnInfo(name = "household_category_uid") val householdCategoryUid: String
)

/**
 * A record waiting to be published. Each upload attempt seals a new batch from
 * the records' current state and stamps its [batchId] on the rows it took; the
 * ack deletes those rows. A later edit replaces the row with [batchId] cleared,
 * so a stale ack never deletes it.
 */
@Entity(
    tableName = "household_outbox",
    foreignKeys = [ForeignKey(entity = HouseholdEntity::class, parentColumns = ["id"], childColumns = ["household_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["household_id", "kind", "record_uid"], unique = true)]
)
data class HouseholdOutboxEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "household_id") val householdId: String,
    val kind: HouseholdOutboxKind,
    /** Entry, category, budget, bill or event uid, a membership log hash, or the household id. */
    @ColumnInfo(name = "record_uid") val recordUid: String,
    /** Earliest upload time from the owner's per-account delay; null holds it until the owner taps. */
    @ColumnInfo(name = "not_before") val notBefore: Long? = null,
    @ColumnInfo(name = "batch_id") val batchId: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long
)

/** A fetched envelope not yet applied (e.g. its epoch or author isn't known yet). */
@Entity(
    tableName = "household_inbox",
    foreignKeys = [ForeignKey(entity = HouseholdEntity::class, parentColumns = ["id"], childColumns = ["household_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["household_id", "received_seq"], unique = true)]
)
data class HouseholdInboxEntity(
    @PrimaryKey @ColumnInfo(name = "batch_id") val batchId: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    /** Allocated locally in fetch order, which is mailbox order; envelopes are applied in it. */
    @ColumnInfo(name = "received_seq") val receivedSeq: Long,
    val envelope: ByteArray,
    @ColumnInfo(name = "received_at") val receivedAt: Long
)

/**
 * Which of my accounts feed the household, and after what delay. Local only:
 * never published, never in the backup, invisible to the partner. A row exists
 * once the owner touched the account; no row means not shared.
 */
@Entity(tableName = "household_account_share", primaryKeys = ["bank_name", "account_last4"])
data class HouseholdAccountShareEntity(
    /** As on the transaction; "" for transactions without one (cash, manual). */
    @ColumnInfo(name = "bank_name") val bankName: String,
    @ColumnInfo(name = "account_last4") val accountLast4: String,
    val shared: Boolean = false,
    val delay: HouseholdShareDelay = HouseholdShareDelay.ASK,
    /** When sharing was last turned on; nothing created before it is published (no history backfill). */
    @ColumnInfo(name = "shared_since") val sharedSince: Long? = null
)

/** One of my accounts as the share settings key it ("" for transactions without one). */
data class HouseholdAccount(
    @ColumnInfo(name = "bank_name") val bankName: String,
    @ColumnInfo(name = "account_last4") val accountLast4: String
)

/** A recent transaction as the setup preview shows it. */
data class HouseholdPreviewRow(
    @ColumnInfo(name = "amount") val amount: BigDecimal,
    @ColumnInfo(name = "currency") val currency: String,
    @ColumnInfo(name = "merchant_name") val merchantName: String,
    @ColumnInfo(name = "date_time") val dateTime: LocalDateTime
)

/** How long after a transaction lands it goes to the household. */
enum class HouseholdShareDelay(val millis: Long?) {
    NOW(0),
    DELAY_15(15 * 60_000L),
    /** Held until the owner taps. */
    ASK(null)
}

enum class HouseholdSyncStop {
    /** A backup was restored in place; only a re-pair resumes. */
    RESTORE,
    /** The mailbox showed phones different chains, or an epoch handed out different keys. */
    FORK,
    /** This phone's keys aren't the ones the log pins (a device transfer or a wiped Keystore). */
    IDENTITY,
    /** I was replaced, or I'm the last member: the household is over for this phone. */
    ENDED
}

enum class HouseholdRole { ADULT, CHILD }
enum class HouseholdSharingMode { SELECTED, ONE_POT }
enum class HouseholdMembershipKind { CREATE, ADD, EPOCH, KEY_CHANGE, REPLACE, LEAVE, REMOVE }
enum class HouseholdOutboxKind { ENTRY, CATEGORY, MEMBERSHIP, BUDGET, BILL, EVENT, HOUSEHOLD, GOAL }

/** Later layers add allowance kinds. */
enum class HouseholdEventKind {
    BILL_PAID,

    /** Money that moved between two members, in the bank or as cash. */
    SETTLEMENT,

    /** Takes back the settlement or contribution its uid names. */
    REVERSAL,

    /** Money its author put toward a shared goal, in the goal's currency. */
    CONTRIBUTION
}

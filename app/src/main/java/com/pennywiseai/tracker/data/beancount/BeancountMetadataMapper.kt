package com.pennywiseai.tracker.data.beancount

import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoField
import java.util.Locale

/**
 * Universal metadata and date/time normalizer for Beancount ledgers.
 * Maps arbitrary vendor and third-party metadata keys to standard PennyWise domain attributes.
 */
object BeancountMetadataMapper {

    data class NormalizedMetadata(
        val parsedTime: LocalTime,
        val parsedDate: LocalDate?,
        val note: String?,
        val reference: String?,
        val smsSender: String?,
        val smsBody: String?,
        val latitude: Double?,
        val longitude: Double?,
        val isRecurring: Boolean,
        val profileId: Long?,
        val excludedFromAnalytics: Boolean,
        val explicitHash: String?,
        val finalDescription: String?,
        val isDuplicate: Boolean = false,
        val duplicateOfHash: String? = null
    )

    private val TIME_PATTERNS = listOf(
        DateTimeFormatter.ofPattern("HH:mm:ss"),
        DateTimeFormatter.ofPattern("HH:mm"),
        DateTimeFormatter.ofPattern("HH:mm:ss.SSS"),
        DateTimeFormatter.ofPattern("hh:mm:ss a", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("h:mm:ss a", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("hh:mm a", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    )

    private val DATETIME_PATTERNS = listOf(
        DateTimeFormatter.ISO_OFFSET_DATE_TIME,
        DateTimeFormatter.ISO_LOCAL_DATE_TIME,
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
        DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm"),
        DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm:ss"),
        DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss"),
        DateTimeFormatter.ofPattern("MM/dd/yyyy HH:mm:ss")
    )

    private val TIME_KEYS = listOf(
        "time", "time_stamp", "timestamp", "datetime", "date_time", "dateTime",
        "created_at", "txn_time", "trans_time", "transaction_time"
    )

    private val NOTE_KEYS = listOf(
        "note", "description", "memo", "comment", "remark", "remarks", "details", "narrative"
    )

    private val REFERENCE_KEYS = listOf(
        "networkReferenceId", "reference", "reference_id", "ref", "ref_no",
        "utr", "rrn", "upi_ref", "txn_id", "transaction_id", "cheque_no", "check_no"
    )

    private val SMS_SENDER_KEYS = listOf("sender", "sms_sender", "smsSender", "from_sender")
    private val SMS_BODY_KEYS = listOf("body", "sms_body", "sms", "smsBody", "raw_sms", "message", "raw_message")

    private val LAT_KEYS = listOf("placeLat", "latitude", "lat", "place_lat", "sms_lat")
    private val LON_KEYS = listOf("placeLon", "longitude", "lon", "lng", "place_lon", "place_lng", "sms_long")

    private val STATUS_KEYS = listOf("status", "recurring", "is_recurring", "frequency")
    private val CLASSIFICATION_KEYS = listOf("classification", "profile", "business", "is_business", "account_type")
    private val EXCLUDED_KEYS = listOf("excluded_from_analytics", "exclude_analytics", "excluded", "analytics_excluded", "ignore_stats")
    private val DUPLICATE_KEYS = listOf("is_duplicate", "duplicate")
    private val DUPLICATE_OF_HASH_KEYS = listOf("duplicate_of_hash", "duplicate_of")
    private val HASH_KEYS = listOf("transaction_hash", "pennywise_hash", "hash", "uuid", "import_uuid")

    private val KNOWN_SYSTEM_KEYS = setOf(
        "id", "pennywise_id", "amount", "currency", "bank_account", "category_account",
        "transaction_type", "tags", "splits", "balance_after", "sms_locAccuracy",
        "links", "link", "linked_transactions", "duplicate_of_hash", "duplicate_of", "is_duplicate", "duplicate"
    )

    fun normalize(
        metadata: Map<String, String>,
        directiveDate: LocalDate,
        isDirectiveExcluded: Boolean = false,
        isDirectiveDuplicate: Boolean = false
    ): NormalizedMetadata {
        // 1. Time & DateTime extraction
        var extractedTime: LocalTime? = null
        var extractedDate: LocalDate? = null

        for (k in TIME_KEYS) {
            val v = metadata[k]?.trim() ?: continue
            if (v.isEmpty()) continue

            // Attempt epoch timestamp (millis or seconds)
            if (v.all { it.isDigit() }) {
                val epochNum = v.toLongOrNull()
                if (epochNum != null) {
                    val instant = if (v.length <= 10) Instant.ofEpochSecond(epochNum) else Instant.ofEpochMilli(epochNum)
                    val ldt = LocalDateTime.ofInstant(instant, ZoneId.systemDefault())
                    extractedTime = ldt.toLocalTime()
                    extractedDate = ldt.toLocalDate()
                    break
                }
            }

            // Attempt full datetime
            var parsedLdt: LocalDateTime? = null
            for (fmt in DATETIME_PATTERNS) {
                try {
                    parsedLdt = LocalDateTime.parse(v, fmt)
                    break
                } catch (e: Exception) {
                    try {
                        val odt = OffsetDateTime.parse(v, fmt)
                        parsedLdt = odt.toLocalDateTime()
                        break
                    } catch (e2: Exception) {
                        // ignore and try next
                    }
                }
            }
            if (parsedLdt != null) {
                extractedTime = parsedLdt.toLocalTime()
                extractedDate = parsedLdt.toLocalDate()
                break
            }

            // Attempt time-only
            var parsedLt: LocalTime? = null
            for (fmt in TIME_PATTERNS) {
                try {
                    parsedLt = LocalTime.parse(v, fmt)
                    break
                } catch (e: Exception) {
                    // ignore
                }
            }
            if (parsedLt != null) {
                extractedTime = parsedLt
                break
            }
        }

        val finalTime = extractedTime ?: LocalTime.NOON

        // 2. Note / Description
        var explicitNote: String? = null
        for (k in NOTE_KEYS) {
            val v = metadata[k]?.trim()
            if (!v.isNullOrBlank()) {
                explicitNote = v
                break
            }
        }

        // 3. Reference / UTR
        var reference: String? = null
        for (k in REFERENCE_KEYS) {
            val v = metadata[k]?.trim()
            if (!v.isNullOrBlank()) {
                reference = v
                break
            }
        }

        // 4. SMS Sender & Body
        var smsSender: String? = null
        for (k in SMS_SENDER_KEYS) {
            val v = metadata[k]?.trim()
            if (!v.isNullOrBlank()) {
                smsSender = v
                break
            }
        }

        var smsBody: String? = null
        for (k in SMS_BODY_KEYS) {
            val v = metadata[k]?.trim()
            if (!v.isNullOrBlank()) {
                smsBody = v
                break
            }
        }

        // 5. Location
        var lat: Double? = null
        for (k in LAT_KEYS) {
            val v = metadata[k]?.toDoubleOrNull()
            if (v != null) {
                lat = v
                break
            }
        }

        var lon: Double? = null
        for (k in LON_KEYS) {
            val v = metadata[k]?.toDoubleOrNull()
            if (v != null) {
                lon = v
                break
            }
        }

        if (lat == null && lon == null) {
            val combinedLoc = metadata["location"] ?: metadata["geo"]
            if (!combinedLoc.isNullOrBlank()) {
                val cleanLoc = combinedLoc.removePrefix("geo:").trim()
                val parts = cleanLoc.split(",")
                if (parts.size >= 2) {
                    lat = parts[0].trim().toDoubleOrNull()
                    lon = parts[1].trim().toDoubleOrNull()
                }
            }
        }

        // 6. Status (Recurring vs One-Time)
        var isRecurring = false
        for (k in STATUS_KEYS) {
            val v = metadata[k]?.trim()?.lowercase(Locale.ENGLISH) ?: continue
            if (v.contains("recurring") || v.contains("subscription") || v.contains("autopay") || v == "true" || v == "1") {
                isRecurring = true
                break
            }
        }

        // 7. Classification (Business vs Personal)
        var profileId: Long? = null
        for (k in CLASSIFICATION_KEYS) {
            val v = metadata[k]?.trim()?.lowercase(Locale.ENGLISH) ?: continue
            if (v.contains("business") || v.contains("work") || v == "true" || v == "1") {
                profileId = ProfileEntity.BUSINESS_ID
                break
            } else if (v.contains("personal")) {
                profileId = ProfileEntity.PERSONAL_ID
                break
            }
        }

        // 8. Excluded from Analytics
        var excluded = isDirectiveExcluded
        if (!excluded) {
            for (k in EXCLUDED_KEYS) {
                val v = metadata[k]?.trim()?.lowercase(Locale.ENGLISH) ?: continue
                if (v == "true" || v == "1" || v == "yes") {
                    excluded = true
                    break
                }
            }
        }

        // 9. Hash & Duplicate linking
        var explicitHash: String? = null
        for (k in HASH_KEYS) {
            val v = metadata[k]?.trim()
            if (!v.isNullOrBlank()) {
                explicitHash = v
                break
            }
        }

        var isDuplicate = isDirectiveDuplicate
        if (!isDuplicate) {
            for (k in DUPLICATE_KEYS) {
                val v = metadata[k]?.trim()?.lowercase(Locale.ENGLISH) ?: continue
                if (v == "true" || v == "1" || v == "yes") {
                    isDuplicate = true
                    break
                }
            }
        }
        var duplicateOfHash: String? = null
        for (k in DUPLICATE_OF_HASH_KEYS) {
            val v = metadata[k]?.trim()
            if (!v.isNullOrBlank()) {
                duplicateOfHash = v
                break
            }
        }

        // 10. Unmapped metadata preservation
        val allHandledKeys = mutableSetOf<String>().apply {
            addAll(TIME_KEYS)
            addAll(NOTE_KEYS)
            addAll(REFERENCE_KEYS)
            addAll(SMS_SENDER_KEYS)
            addAll(SMS_BODY_KEYS)
            addAll(LAT_KEYS)
            addAll(LON_KEYS)
            addAll(STATUS_KEYS)
            addAll(CLASSIFICATION_KEYS)
            addAll(EXCLUDED_KEYS)
            addAll(DUPLICATE_KEYS)
            addAll(DUPLICATE_OF_HASH_KEYS)
            addAll(HASH_KEYS)
            addAll(KNOWN_SYSTEM_KEYS)
            add("location")
            add("geo")
        }

        val unmappedEntries = metadata.filter { (k, v) ->
            !allHandledKeys.contains(k) &&
                !k.equals("links", ignoreCase = true) &&
                !k.equals("link", ignoreCase = true) &&
                !v.contains("pw-")
        }
        val finalDescription = if (unmappedEntries.isNotEmpty()) {
            val unmappedString = unmappedEntries.entries.joinToString(", ") { "${it.key}: ${it.value}" }
            if (explicitNote.isNullOrBlank()) {
                "[$unmappedString]"
            } else {
                "$explicitNote\n[$unmappedString]"
            }
        } else {
            explicitNote
        }

        return NormalizedMetadata(
            parsedTime = finalTime,
            parsedDate = extractedDate,
            note = explicitNote,
            reference = reference,
            smsSender = smsSender,
            smsBody = smsBody,
            latitude = lat,
            longitude = lon,
            isRecurring = isRecurring,
            profileId = profileId,
            excludedFromAnalytics = excluded,
            explicitHash = explicitHash,
            finalDescription = finalDescription,
            isDuplicate = isDuplicate,
            duplicateOfHash = duplicateOfHash
        )
    }
}

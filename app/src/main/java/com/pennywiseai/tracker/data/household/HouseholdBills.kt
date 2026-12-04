package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdBillEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEventEntity
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

internal fun HouseholdBillEntity.toRecord() = BillRecord(
    uid = uid,
    name = name,
    amount = amount?.toPlainString().orEmpty(),
    currency = currency,
    firstDue = firstDue.toString(),
    everyMonths = everyMonths,
    assignee = assigneeMemberUid,
    lamport = lamport,
    editedBy = editedByMemberUid,
    tombstone = tombstone,
    sig = signature?.let(::b64).orEmpty()
)

internal fun HouseholdEventEntity.toRecord() = EventRecord(
    uid = uid,
    kind = kind.name,
    author = authorMemberUid,
    skipped = skipped,
    amount = amount?.toPlainString().orEmpty(),
    currency = currency.orEmpty(),
    at = at,
    sig = signature?.let(::b64).orEmpty(),
    originalAmount = originalAmount?.toPlainString().orEmpty(),
    originalCurrency = originalCurrency.orEmpty()
)

/** Where a shared bill stands on a given day. */
data class BillStatus(
    val bill: HouseholdBillEntity,
    /** The occurrence to settle next. */
    val due: LocalDate,
    /** [due] has passed unsettled. */
    val overdue: Boolean,
    /** How the occurrence before [due] was settled, if it was. */
    val last: HouseholdEventEntity?
)

/**
 * Due dates of shared bills, from the replicated bill and its events alone, so every
 * phone works out the same thing. Dates are in the household time zone.
 */
object HouseholdBills {

    fun occurrenceUid(billUid: String, due: LocalDate) = "bill:$billUid:$due"

    /** The [k]th due date: a day past a short month's end falls on its last day (31 Jan, 28 Feb, 31 Mar). */
    fun dueDate(bill: HouseholdBillEntity, k: Long): LocalDate = bill.firstDue.plusMonths(k * bill.everyMonths)

    /** The index of the last due date on or before [date]; -1 before the first. */
    private fun index(bill: HouseholdBillEntity, date: LocalDate): Long {
        if (bill.firstDue.isAfter(date)) return -1
        var k = maxOf(0, ChronoUnit.MONTHS.between(bill.firstDue, date) / bill.everyMonths - 1)
        while (!dueDate(bill, k + 1).isAfter(date)) k++
        return k
    }

    /**
     * The occurrence to settle next on [today]: the latest one up to today if nobody marked it (overdue
     * when before today), else the next unmarked one. An older unmarked one is left behind, so a month
     * nobody marked doesn't hold the bill back forever.
     */
    fun status(bill: HouseholdBillEntity, events: Map<String, HouseholdEventEntity>, today: LocalDate): BillStatus {
        fun event(k: Long) = events[occurrenceUid(bill.uid, dueDate(bill, k))]
        val latest = index(bill, today)
        var k = if (latest >= 0 && event(latest) == null) latest else latest + 1
        // A phone may mark several future occurrences paid. Each step consumes one stored event.
        while (event(k) != null) k++
        val due = dueDate(bill, k)
        return BillStatus(bill, due, due.isBefore(today), if (k > 0) event(k - 1) else null)
    }

    fun isOccurrence(bill: HouseholdBillEntity, day: LocalDate): Boolean {
        val k = index(bill, day)
        return k >= 0 && dueDate(bill, k) == day
    }

    /** My live bills with an unmarked occurrence on [day]: the ones this phone reminds about. */
    fun mineDueOn(bills: List<HouseholdBillEntity>, events: Map<String, HouseholdEventEntity>, me: String, day: LocalDate): List<HouseholdBillEntity> =
        bills.filter { bill ->
            !bill.tombstone && bill.assigneeMemberUid == me && isOccurrence(bill, day) && events[occurrenceUid(bill.uid, day)] == null
        }

    /**
     * What the reminder does for the occurrences [due] now, given those [reminded] before: [Reminder.post] when
     * one is new to this phone (a hand-over or a sync after the morning run) and [mayPost]; otherwise it only
     * updates or removes one still showing, so a dismissed reminder doesn't come back on the next sync.
     */
    fun reminder(due: Set<String>, reminded: Set<String>, mayPost: Boolean): Reminder {
        val post = mayPost && !reminded.containsAll(due)
        return Reminder(due.size, post, if (post) due else reminded intersect due)
    }

    fun mayPostReminder(now: ZonedDateTime): Boolean = now.hour >= REMINDER_HOUR

    fun nextReminderCheck(now: ZonedDateTime): ZonedDateTime {
        val day = if (mayPostReminder(now)) now.toLocalDate().plusDays(1) else now.toLocalDate()
        return day.atTime(REMINDER_HOUR, 0).atZone(now.zone)
    }

    data class Reminder(val count: Int, val post: Boolean, val reminded: Set<String>)

    private const val REMINDER_HOUR = 9
}

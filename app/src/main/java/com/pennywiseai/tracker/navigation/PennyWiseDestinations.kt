package com.pennywiseai.tracker.navigation

import androidx.navigation3.runtime.NavKey
import com.pennywiseai.tracker.data.database.entity.BudgetScope
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

// Navigation 3 keys: @Serializable so rememberNavBackStack survives process death.
// Their properties are also handed to each entry's SavedStateHandle (see RouteArgs).
@Serializable
data object AppLock : NavKey

@Serializable
data object OnBoarding : NavKey

@Serializable
data object Home : NavKey

/** The Transactions tab; any filter set means a drill-down (shows a back arrow). */
@Serializable
data class Transactions(
    val category: String? = null,
    val merchant: String? = null,
    val period: String? = null,
    val currency: String? = null,
    val focusSearch: Boolean = false,
    val type: String? = null,
    val startDate: Long? = null,
    val endDate: Long? = null,
    val account: String? = null,
    val tag: String? = null,
    /** Accounts whose rows an Analytics figure left out. */
    val leftOutAccounts: Set<String> = emptySet(),
    /** A second tag the rows must carry too (an Analytics tag row drilled into under a tag filter). */
    val alsoTag: String? = null,
    /** Only rows written in [currency], even in unified mode: the list behind one currency's figure. */
    val currencyOnly: Boolean = false,
    /** Convert every matching row to the figure's [currency], even if preferences change. */
    val unifiedCurrencyPinned: Boolean = false,
    /**
     * Only [profileId]'s rows (null for all profiles), whatever profile is selected: the list
     * behind a figure worked out in that profile. The selection itself is left as it is.
     */
    val profilePinned: Boolean = false,
    val profileId: Long? = null,
    /** Keeps [category] on even when its days hold no rows in it: the list behind a figure in that category. */
    val categoryPinned: Boolean = false,
    /** Subcategories counted separately from the selected figure. */
    val excludedCategories: List<String> = emptyList(),
    // Set by an explicit open from Home ("See all", search): a new entry, so the
    // list's ViewModel starts over instead of keeping filters picked in the tab.
    val openId: Long = 0L
) : NavKey

@Serializable
data object Settings : NavKey

/** A page of the Settings hub. */
@Serializable
// Saved navigation stores the position, so new sections go last.
enum class SettingsSection { TRACKING, ACCOUNTS, PLANNING, CURRENCY, FORMATS, NOTIFICATIONS, SECURITY, DATA, AI, DEVELOPER, WIDGETS }

@Serializable
data class SettingsPage(val section: SettingsSection) : NavKey

@Serializable
data object Categories : NavKey

/** What the Plan tab shows. */
@Serializable
enum class PlanSection { BUDGETS, BILLS, GOALS, CHALLENGES }

/**
 * The Plan tab: budgets, bills, goals and challenges behind one switch. [request] makes each explicit
 * "open Plan on X" a new key, so it shows X even when the tab last showed another section.
 * [focusId] is the budget or bill (by [section]) a Home row was tapped on, shown first.
 */
@Serializable
data class Plan(
    val section: PlanSection = PlanSection.BUDGETS,
    val request: Long = 0,
    val focusId: Long? = null,
) : NavKey

@Serializable
data object Analytics : NavKey

@Serializable
data object Chat : NavKey

@Serializable
data class TransactionDetail(val transactionId: Long) : NavKey

/** Which form the Add screen opens on. */
@Serializable
enum class AddForm { TRANSACTION, SUBSCRIPTION }

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class AddTransaction(
    val sourceTransactionId: Long? = null,
    val sharedText: String? = null,
    // The quick add sheet's draft ("More details"): what was typed there.
    val amount: String? = null,
    val merchant: String? = null,
    val category: String? = null,
    val bankName: String? = null,
    val accountLast4: String? = null,
    // Where a spoken transfer goes.
    val toBankName: String? = null,
    val toAccountLast4: String? = null,
    // A suggestion from Unrecognized SMS (#994): its currency, type and SMS time,
    // and the SMS row to hide once the transaction is saved.
    val currency: String? = null,
    val type: String? = null,
    val dateTime: String? = null,
    val unrecognizedSmsId: Long? = null,
    // An automation app's note (see AddAutomation).
    val note: String? = null,
    // Bills' "+" opens the Subscription form directly.
    val form: AddForm = AddForm.TRANSACTION,
    // Unique per open, so two Add screens on the stack never share one ViewModel/draft
    // (Navigation 3 keys an entry's ViewModels by its key). Always encoded, so the
    // same value comes back after process death.
    @EncodeDefault val openId: Long = System.nanoTime(),
) : NavKey

@Serializable
data class AccountDetail(val bankName: String, val accountLast4: String) : NavKey

@Serializable
data object UnrecognizedSms : NavKey

@Serializable
data object Faq : NavKey

@Serializable
// offerApplyRuleId: a rule just created, whose "apply to past transactions" sheet the list offers once.
data class Rules(val offerApplyRuleId: String? = null) : NavKey

@Serializable
data class CreateRule(val ruleId: String? = null, val duplicateFromId: String? = null) : NavKey

@Serializable
data object ExchangeRates : NavKey

/** The Budgets screen; [createGoal] starts "New goal" on open (Pro gate included), as the goals widget's "+" does. */
@Serializable
data class BudgetGroups(
    val createGoal: Boolean = false,
    // Distinct per widget tap: entries are keyed by value, so a repeated "+" needs
    // a new key to get a fresh screen (and New goal again).
    val tapId: Long = 0L,
    // The budget a Home row was tapped on, while the Plan tab is hidden.
    val focusBudgetId: Long? = null,
) : NavKey

@Serializable
data class BudgetGroupEdit(val groupId: Long = -1L) : NavKey

/**
 * Per-budget history drill-down. The (year, month) selects the period;
 * the screen renders the per-window list (Weekly sub-list or Monthly /
 * One-time window) with each row labelled "Live" or "Frozen as of …".
 */
@Serializable
data class BudgetHistory(
    val groupId: Long,
    val year: Int,
    val month: Int
) : NavKey

/** A savings Goal's own screen (#914). */
@Serializable
data class GoalDetail(val goalId: Long) : NavKey

/** Create (goalId = -1) or edit a Goal. */
@Serializable
data class GoalEdit(val goalId: Long = -1L) : NavKey

/** The list of profiles, to add and edit. */
@Serializable
data object Profiles : NavKey

/** Create (profileId = -1) or edit a profile. */
@Serializable
data class ProfileEdit(val profileId: Long = -1L) : NavKey

@Serializable
data object Loans : NavKey

/** Reimbursable expenses, pending and reimbursed (#1389). */
@Serializable
data object Reimbursements : NavKey

@Serializable
data object RecurringTransactions : NavKey

@Serializable
data class LoanDetail(val loanId: Long) : NavKey

@Serializable
data object TransactionGroups : NavKey

@Serializable
data class TransactionGroupDetail(val groupId: Long) : NavKey

@Serializable
data object ImportStatement : NavKey

@Serializable
data object Webhooks : NavKey

@Serializable
data object AiAccess : NavKey

/** The conscience's own screen, in a language that has its lines. Opens inside the tab. */
@Serializable
data object Conscience : NavKey

/** Developer mode's mascot playground. It opens inside the tab, under the bottom bar. */
@Serializable
data object MascotPlayground : NavKey

@Serializable
data object BackgroundAccess : NavKey

/** "Why didn't my transaction show up?": access, background, last scan, not imported. */
@Serializable
data object SmsCheckup : NavKey

@Serializable
data object LearnedCategories : NavKey

@Serializable
data class TransactionsWithFilter(
    /** Null lists every category: a calendar day's transactions. */
    val category: String? = null,
    /** A raw merchant name, searched for: a transaction's "More from". */
    val merchant: String? = null,
    val period: String? = null,
    val currency: String? = null,
    val startDate: Long? = null,
    val endDate: Long? = null,
    /** Only rows written in [currency], even in unified mode: the list behind one currency's figure. */
    val currencyOnly: Boolean = false,
    /** Every profile's rows, whatever profile is selected: the list behind a budget, which counts them all. */
    val allProfiles: Boolean = false,
    /** Only [profileId]'s rows (null for every profile), whatever profile is selected: the list behind a figure worked out in it. */
    val profilePinned: Boolean = false,
    val profileId: Long? = null,
    /** A "More from"/"More in" row's profile: the list keeps to it when one profile is selected. */
    val rowProfileId: Long? = null,
    /** A budget's other lines, which count their own spend: left out of [category]'s list where they're its sub-categories (#1425). */
    val withoutCategories: List<String> = emptyList(),
    /** The accounts or profile a budget is limited to: the list shows only the rows it counts. */
    val budgetScope: BudgetScope? = null,
    /** A [com.pennywiseai.tracker.domain.model.TransactionTypeFilter] name; null lists every type. */
    val type: String? = null,
    /** One account's rows, by its `"${bankName}_${accountLast4}"` key: an account's balance chart point. */
    val account: String? = null
) : NavKey

/** The payments whose bank message named no account (#801), whenever and in whatever profile. */
internal val missingAccountTransactions = TransactionsWithFilter(
    period = "ALL",
    allProfiles = true,
    account = com.pennywiseai.tracker.data.ledger.MissingAccounts.FILTER_KEY,
)

/**
 * The week, cycle and year reviews; [kind] is a ReviewKind name, the tab it opens on.
 * [weekStart] pins the Week tab to a date, for the recap that reported that week.
 */
@Serializable
data class Review(val kind: String = "MONTH", val weekStart: String? = null) : NavKey

/** What needs attention this cycle; opened from Home (its menu and section) and the evening recap. */
@Serializable
data object Insights : NavKey

/** A month of daily spend and payments due; opened from Analytics. */
@Serializable
data object SpendCalendar : NavKey

/** Achievements earned and still to earn, worked out from the app's history. */
@Serializable
data object Achievements : NavKey

/** What you own minus what you owe; opened from Home (on its currency) and Manage Accounts. */
@Serializable
data class NetWorth(val currency: String? = null) : NavKey

/**
 * The share studio. [kind] is a ShareKind name, the card it opens on. A review passes
 * the period it shows as [reviewKind] (a ReviewKind name), [offset] and the epoch day
 * [today] the offset counts from; a goal passes [goalId]; one achievement passes its key
 * as [achievement]. Without them it opens on the last finished cycle.
 */
@Serializable
data class ShareStudio(
    val kind: String? = null,
    val reviewKind: String? = null,
    val offset: Int = 0,
    val goalId: Long = -1L,
    val today: Long? = null,
    val achievement: String? = null,
) : NavKey

// Screens inside MainScreen's tab stacks (Settings, SettingsPage, Categories, Faq
// and ImportStatement live only there; UnrecognizedSms also opens on the root stack).
/** The Bills screen; [focusBillId] is the bill a Home row was tapped on while the Plan tab is hidden. */
@Serializable
data class Subscriptions(val focusBillId: Long? = null) : NavKey

@Serializable
data object Appearance : NavKey

@Serializable
data object ManageAccounts : NavKey

@Serializable
data object AddAccount : NavKey

@Serializable
data class BalanceHistory(val bankName: String, val accountLast4: String) : NavKey

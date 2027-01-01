package com.pennywiseai.tracker

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.pennywiseai.tracker.data.repository.AppLockRepository
import com.pennywiseai.tracker.navigation.PlanSection
import com.pennywiseai.tracker.presentation.add.AddAutomation
import com.pennywiseai.tracker.receiver.SmsBroadcastReceiver
import com.pennywiseai.tracker.utils.withLatinDigits
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    companion object {
        const val EXTRA_OPEN_ADD_TRANSACTION = "com.pennywiseai.tracker.OPEN_ADD_TRANSACTION"
        const val EXTRA_OPEN_UNRECOGNIZED = "com.pennywiseai.tracker.OPEN_UNRECOGNIZED"

        /** The quick add sheet's draft, carried into the full form by "More details". */
        const val EXTRA_ADD_AMOUNT = "com.pennywiseai.tracker.ADD_AMOUNT"
        const val EXTRA_ADD_MERCHANT = "com.pennywiseai.tracker.ADD_MERCHANT"
        const val EXTRA_ADD_CATEGORY = "com.pennywiseai.tracker.ADD_CATEGORY"
        const val EXTRA_ADD_BANK = "com.pennywiseai.tracker.ADD_BANK"
        const val EXTRA_ADD_LAST4 = "com.pennywiseai.tracker.ADD_LAST4"
        const val EXTRA_ADD_TO_BANK = "com.pennywiseai.tracker.ADD_TO_BANK"
        const val EXTRA_ADD_TO_LAST4 = "com.pennywiseai.tracker.ADD_TO_LAST4"

        /** An SMS suggestion's notification (#994): what [AddTransaction] carries beyond the draft. */
        const val EXTRA_ADD_CURRENCY = "com.pennywiseai.tracker.ADD_CURRENCY"
        const val EXTRA_ADD_TYPE = "com.pennywiseai.tracker.ADD_TYPE"
        const val EXTRA_ADD_DATE_TIME = "com.pennywiseai.tracker.ADD_DATE_TIME"
        const val EXTRA_ADD_SMS_ID = "com.pennywiseai.tracker.ADD_SMS_ID"

        /** Goal widgets (#914): open a goal, the Budgets screen, or "New goal" there. */
        const val EXTRA_OPEN_GOAL_ID = "com.pennywiseai.tracker.OPEN_GOAL_ID"
        // A trip's reminder opens that group.
        const val EXTRA_OPEN_GROUP_ID = "com.pennywiseai.tracker.OPEN_GROUP_ID"
        const val EXTRA_OPEN_REVIEW = "com.pennywiseai.tracker.OPEN_REVIEW"
        const val EXTRA_REVIEW_WEEK_START = "com.pennywiseai.tracker.REVIEW_WEEK_START"
        // Set by the evening recap when Insights has an alert.
        const val EXTRA_OPEN_INSIGHTS = "com.pennywiseai.tracker.OPEN_INSIGHTS"
        private const val KEY_LAUNCH_PENDING = "launch_request_pending"
        private const val KEY_LAUNCH_INTENT = "launch_request_intent"
        const val EXTRA_OPEN_GOALS = "com.pennywiseai.tracker.OPEN_GOALS"
        const val EXTRA_OPEN_BUDGETS = "com.pennywiseai.tracker.OPEN_BUDGETS"
        /** The Safe to spend widget: Home, where its breakdown is. */
        const val EXTRA_OPEN_HOME = "com.pennywiseai.tracker.OPEN_HOME"
        const val EXTRA_OPEN_BILLS = "com.pennywiseai.tracker.OPEN_BILLS"
        const val EXTRA_CREATE_GOAL = "com.pennywiseai.tracker.CREATE_GOAL"

        /** The pie widget: this cycle's spending in the pie's currency, under the pie's type filter. */
        const val EXTRA_OPEN_SPENDING_CURRENCY = "com.pennywiseai.tracker.OPEN_SPENDING_CURRENCY"
        const val EXTRA_OPEN_SPENDING_TYPE = "com.pennywiseai.tracker.OPEN_SPENDING_TYPE"
        const val EXTRA_OPEN_SPENDING_CURRENCY_ONLY = "com.pennywiseai.tracker.OPEN_SPENDING_CURRENCY_ONLY"
        const val EXTRA_OPEN_SPENDING_START = "com.pennywiseai.tracker.OPEN_SPENDING_START"
        /** The Challenge widget: Plan's Challenges, with the running one or a way to start one. */
        const val EXTRA_OPEN_CHALLENGES = "com.pennywiseai.tracker.OPEN_CHALLENGES"

        /** The tracking check-up widget: open the SMS check-up. */
        const val EXTRA_OPEN_SMS_CHECKUP = "com.pennywiseai.tracker.OPEN_SMS_CHECKUP"

        /** A question said to the quick add mic: Chat opens with it in the box, not sent. */
        const val EXTRA_CHAT_TEXT = "com.pennywiseai.tracker.CHAT_TEXT"

        /**
         * Deep link that jumps straight to Add Transaction: `pennywise://add`.
         * The single entry point every quick-add surface routes through — the
         * QS tile, the launcher shortcut, and anything the user wires up
         * themselves (Tasker, an OEM gesture, a Pixel Quick Tap macro). It takes
         * the [AddAutomation] keys as query parameters (docs/automation.md).
         */
        const val DEEP_LINK_SCHEME = "pennywise"
        const val DEEP_LINK_HOST_ADD = "add"

        fun addDeepLink(): Uri = "$DEEP_LINK_SCHEME://$DEEP_LINK_HOST_ADD".toUri()

        private const val MAX_SHARED_TEXT = 1000
    }

    // Transaction ID to edit when launched from notification
    var editTransactionId by mutableStateOf<Long?>(null)
        private set

    // Add Transaction to open when launched from a shortcut/widget, with any draft to fill in
    var openAddTransaction by mutableStateOf<com.pennywiseai.tracker.navigation.AddTransaction?>(null)
        private set

    // Screen a goal widget asked for (a nav destination), consumed by PennyWiseApp.
    var widgetDestination by mutableStateOf<androidx.navigation3.runtime.NavKey?>(null)
        private set

    // Text shared to PennyWise from another app; opens Add Transaction pre-filled.
    var sharedText by mutableStateOf<String?>(null)
        private set

    // A question said to the quick add mic (its words wait in ChatDraftInbox): when it was asked.
    var openChat by mutableStateOf<Long?>(null)
        private set

    @Inject lateinit var appLockRepository: AppLockRepository
    @Inject lateinit var chatDrafts: com.pennywiseai.tracker.data.manager.ChatDraftInbox
    @Inject lateinit var inAppUpdateManager: com.pennywiseai.tracker.data.manager.InAppUpdateManager
    @Inject lateinit var smsScanManager: com.pennywiseai.tracker.worker.SmsScanManager
    @Inject lateinit var gmailSyncScheduler: com.pennywiseai.tracker.worker.GmailSyncScheduler
    @Inject lateinit var userPreferencesRepository: com.pennywiseai.tracker.data.preferences.UserPreferencesRepository

    // Play's update sheet reports "No thanks" here, so only a real decline is remembered.
    private val updateFlow = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        inAppUpdateManager.onUpdateFlowResult(it.resultCode)
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(newBase.withLatinDigits())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Install splash screen before super.onCreate(). Held until the hide-amounts
        // switch is read, so a hidden balance never flashes on a cold start.
        installSplashScreen().setKeepOnScreenCondition { !com.pennywiseai.tracker.utils.AmountPrivacy.loaded }

        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // With App Lock on, the Recents card is blank instead of the last screen
        // (balances, transactions), which anyone could read there without unlocking.
        // Hidden until the setting is read, in case the app is left right away.
        hideFromRecents(true)
        lifecycleScope.launch {
            appLockRepository.isAppLockEnabled.distinctUntilChanged().collect(::hideFromRecents)
        }

        // Launch intents (notification, share, Add shortcut/tile, widget) — not on
        // recreation: the restored back stack already holds what they opened, and
        // replaying them would push a fresh screen over it (an Add draft lost on rotate).
        // A request still waiting (e.g. behind the lock screen) is read again, since it
        // lived only in this activity's fields.
        if (savedInstanceState == null) {
            handleLaunchIntent(intent)
        } else if (savedInstanceState.getBoolean(KEY_LAUNCH_PENDING)) {
            // After process death the system hands back the intent that first started this
            // activity, not a later one from onNewIntent: read the saved one.
            val pending = androidx.core.os.BundleCompat.getParcelable(savedInstanceState, KEY_LAUNCH_INTENT, Intent::class.java)
            pending?.let { setIntent(it) }
            handleLaunchIntent(intent)
        }

        val editCompleteCallback = { editTransactionId = null }
        val addShortcutCallback = { openAddTransaction = null }
        val sharedTextCallback = { sharedText = null }

        // A binder call to the system on every launch; nothing on screen waits for it.
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.Default) { registerQuickAddShortcut() }

        // Before Android 9 a recreated window hands focus to its first text field, which
        // opens the keyboard after a rotation or theme change (#1685). The content frame
        // takes that default focus instead; a tap or an explicit request still focuses a field.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            findViewById<android.view.ViewGroup>(android.R.id.content).apply {
                isFocusableInTouchMode = true
                descendantFocusability = android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS
            }
        }
        setContent {
            val updateReady by inAppUpdateManager.restartPrompt.collectAsStateWithLifecycle()
            PennyWiseApp(
                editTransactionId = editTransactionId,
                openAddTransaction = openAddTransaction,
                onEditComplete = editCompleteCallback,
                onAddTransactionShortcutHandled = addShortcutCallback,
                sharedText = sharedText,
                onSharedTextHandled = sharedTextCallback,
                widgetDestination = widgetDestination,
                onWidgetDestinationHandled = { widgetDestination = null },
                openChat = openChat,
                onOpenChatHandled = {
                    openChat = null
                    chatDrafts.requestOpen()
                },
                updateReady = updateReady,
                onUpdateCheck = { stillSafe -> inAppUpdateManager.checkForUpdate(this, updateFlow, stillSafe) },
                onUpdateRestart = inAppUpdateManager::completeUpdate,
                onUpdateLater = inAppUpdateManager::dismissRestart
            )
        }
    }

    /**
     * Before Android 13 there's no setRecentsScreenshotEnabled, and marking the
     * window secure only as the app pauses is too late: a gesture-navigation
     * swipe to Recents captures the card while the app is still resumed. So
     * there the window stays secure while App Lock is on, which also blocks
     * screenshots in the app.
     */
    private fun hideFromRecents(hide: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(!hide)
        } else if (hide) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    override fun onStart() {
        super.onStart()
        // Only once a scan has finished: before that, onboarding owns the first one.
        lifecycleScope.launch {
            if (userPreferencesRepository.getLastScanTimestamp().first() != null) smsScanManager.catchUpOnForeground()
        }
        lifecycleScope.launch { gmailSyncScheduler.syncSoon() }
    }

    override fun onResume() {
        super.onResume()
        // The 24-hour clock is a system setting with no config change; pick it up on return.
        com.pennywiseai.tracker.utils.AppDates.use24Hour = android.text.format.DateFormat.is24HourFormat(this)
        // SMS access and background limits are changed in system Settings, which the
        // tracking check-up widget can't hear about; coming back here is the moment.
        com.pennywiseai.tracker.widget.WidgetRefresher.refreshTrackingCheckup(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val pending = editTransactionId != null || openAddTransaction != null || sharedText != null ||
            widgetDestination != null || openChat != null
        outState.putBoolean(KEY_LAUNCH_PENDING, pending)
        if (pending) outState.putParcelable(KEY_LAUNCH_INTENT, intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The intent a recreation reads again if its request is still pending.
        setIntent(intent)
        // Handle intent when activity is already running
        handleLaunchIntent(intent)
    }

    /**
     * An automation's Add (the action or `pennywise://add`) opens only the checked form.
     * Before Android 13 another app can name this class directly, skipping
     * [com.pennywiseai.tracker.presentation.add.AddAutomationActivity], so its chat or
     * widget extras must not be read, and a malformed bundle must not crash the read.
     */
    private fun handleLaunchIntent(intent: Intent?) {
        intent ?: return
        if (intent.action == AddAutomation.ACTION_ADD_TRANSACTION || intent.isAddDeepLink()) {
            openAddTransaction = AddAutomation.prefill { key -> intent.automationValue(key) }
            return
        }
        handleEditIntent(intent)
        handleWidgetIntent(intent)
    }

    private fun handleWidgetIntent(intent: Intent?) {
        intent ?: return
        val goalId = intent.getLongExtra(EXTRA_OPEN_GOAL_ID, -1L)
        val spendingCurrency = intent.getStringExtra(EXTRA_OPEN_SPENDING_CURRENCY)
        val spendingStart = intent.getStringExtra(EXTRA_OPEN_SPENDING_START)
            ?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
        val groupId = intent.getLongExtra(EXTRA_OPEN_GROUP_ID, -1L)
        widgetDestination = when {
            goalId > 0 -> com.pennywiseai.tracker.navigation.GoalDetail(goalId)
            groupId > 0 -> com.pennywiseai.tracker.navigation.TransactionGroupDetail(groupId)
            !spendingCurrency.isNullOrBlank() ->
                com.pennywiseai.tracker.navigation.TransactionsWithFilter(
                    // The pie's own days, cycle start through today, like Home's figure links: a
                    // future-dated row this cycle isn't in the pie, so it isn't in the list either.
                    // A snapshot from before the start was saved falls back to the whole cycle.
                    period = if (spendingStart != null) {
                        com.pennywiseai.tracker.presentation.common.TimePeriod.CUSTOM.name
                    } else {
                        com.pennywiseai.tracker.presentation.common.TimePeriod.THIS_MONTH.name
                    },
                    startDate = spendingStart?.toEpochDay(),
                    endDate = spendingStart?.let { maxOf(it, java.time.LocalDate.now()).toEpochDay() },
                    currency = spendingCurrency,
                    type = intent.getStringExtra(EXTRA_OPEN_SPENDING_TYPE),
                    // Pinned outside unified mode, so the list stays on the pie's currency
                    // even when that isn't the base currency the list would open on.
                    currencyOnly = intent.getBooleanExtra(EXTRA_OPEN_SPENDING_CURRENCY_ONLY, false),
                )
            intent.getBooleanExtra(EXTRA_OPEN_UNRECOGNIZED, false) ->
                com.pennywiseai.tracker.navigation.UnrecognizedSms
            intent.hasExtra(EXTRA_OPEN_REVIEW) ->
                com.pennywiseai.tracker.navigation.Review(
                    kind = intent.getStringExtra(EXTRA_OPEN_REVIEW) ?: "WEEK",
                    weekStart = intent.getStringExtra(EXTRA_REVIEW_WEEK_START),
                )
            intent.getBooleanExtra(EXTRA_OPEN_INSIGHTS, false) ->
                com.pennywiseai.tracker.navigation.Insights
            intent.getBooleanExtra(EXTRA_OPEN_SMS_CHECKUP, false) ->
                com.pennywiseai.tracker.navigation.SmsCheckup
            intent.getBooleanExtra(EXTRA_CREATE_GOAL, false) ->
                com.pennywiseai.tracker.navigation.BudgetGroups(
                    createGoal = true, tapId = android.os.SystemClock.elapsedRealtime()
                )
            intent.getBooleanExtra(EXTRA_OPEN_GOALS, false) ->
                com.pennywiseai.tracker.navigation.Plan(PlanSection.GOALS)
            intent.getBooleanExtra(EXTRA_OPEN_BILLS, false) ->
                com.pennywiseai.tracker.navigation.Plan(PlanSection.BILLS)
            intent.getBooleanExtra(EXTRA_OPEN_CHALLENGES, false) ->
                com.pennywiseai.tracker.navigation.Plan(PlanSection.CHALLENGES)
            intent.getBooleanExtra(EXTRA_OPEN_HOME, false) ->
                com.pennywiseai.tracker.navigation.Home
            intent.getBooleanExtra(EXTRA_OPEN_BUDGETS, false) ->
                com.pennywiseai.tracker.navigation.Plan()
            else -> return
        }
    }

    private fun handleEditIntent(intent: Intent?) {
        if (intent?.action == SmsBroadcastReceiver.ACTION_EDIT_TRANSACTION) {
            val transactionId = intent.getLongExtra(SmsBroadcastReceiver.EXTRA_TRANSACTION_ID, -1)
            if (transactionId != -1L) {
                editTransactionId = transactionId
                // A tapped alert auto-cancels without a callback; recount the stack's header.
                SmsBroadcastReceiver.updateAlertGroup(this)
            }
        }
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            // Capped: it travels as a navigation argument and ends up as a note.
            sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.take(MAX_SHARED_TEXT)?.ifEmpty { null }
        }
        intent?.getStringExtra(EXTRA_CHAT_TEXT)?.take(MAX_SHARED_TEXT)?.let {
            chatDrafts.put(it)
            openChat = android.os.SystemClock.elapsedRealtime()
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_ADD_TRANSACTION, false) == true) {
            openAddTransaction = com.pennywiseai.tracker.navigation.AddTransaction(
                amount = intent?.getStringExtra(EXTRA_ADD_AMOUNT),
                merchant = intent?.getStringExtra(EXTRA_ADD_MERCHANT),
                category = intent?.getStringExtra(EXTRA_ADD_CATEGORY),
                bankName = intent?.getStringExtra(EXTRA_ADD_BANK),
                accountLast4 = intent?.getStringExtra(EXTRA_ADD_LAST4),
                toBankName = intent?.getStringExtra(EXTRA_ADD_TO_BANK),
                toAccountLast4 = intent?.getStringExtra(EXTRA_ADD_TO_LAST4),
                currency = intent?.getStringExtra(EXTRA_ADD_CURRENCY),
                type = intent?.getStringExtra(EXTRA_ADD_TYPE),
                dateTime = intent?.getStringExtra(EXTRA_ADD_DATE_TIME),
                unrecognizedSmsId = intent?.getLongExtra(EXTRA_ADD_SMS_ID, -1L)?.takeIf { it > 0 }
            )
        }
    }

    /**
     * The "Add transaction" item under a long-press of the launcher icon.
     *
     * Registered here rather than declared in res/xml so the intent names this
     * activity by component. A static shortcut would have to spell the package
     * out as a literal — which the debug applicationId suffix breaks — and a
     * component-less pennywise:// intent would resolve against any app that
     * claims the scheme.
     */
    private fun registerQuickAddShortcut() {
        val shortcut = ShortcutInfoCompat.Builder(this, "add_transaction")
            .setShortLabel(getString(R.string.shortcut_add_transaction_short))
            .setLongLabel(getString(R.string.shortcut_add_transaction_long))
            .setIcon(IconCompat.createWithResource(this, R.drawable.ic_quick_add))
            .setIntent(Intent(Intent.ACTION_VIEW, addDeepLink(), this, MainActivity::class.java))
            .build()
        ShortcutManagerCompat.setDynamicShortcuts(this, listOf(shortcut))
    }

    /**
     * An extra (Tasker may send a number) or a `pennywise://add?key=…` parameter; null if
     * unreadable. Each read is caught on its own, as in AddAutomationActivity: on Android 12
     * one malformed extra (BadParcelableException) makes every read of the bundle throw.
     */
    private fun Intent.automationValue(key: String): Any? {
        @Suppress("DEPRECATION")
        return runCatching { extras?.get(key) }.getOrNull()
            ?: runCatching { data?.takeIf { it.isHierarchical }?.getQueryParameter(key) }.getOrNull()
    }

    private fun Intent?.isAddDeepLink(): Boolean {
        val data = this?.data ?: return false
        return data.scheme == DEEP_LINK_SCHEME && data.host == DEEP_LINK_HOST_ADD
    }
}

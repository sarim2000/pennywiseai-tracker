package com.pennywiseai.tracker

import com.pennywiseai.tracker.utils.withLatinDigits
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.AppLockRepository
import com.pennywiseai.tracker.receiver.SmsBroadcastReceiver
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

        /** An SMS suggestion's notification (#994): what [AddTransaction] carries beyond the draft. */
        const val EXTRA_ADD_CURRENCY = "com.pennywiseai.tracker.ADD_CURRENCY"
        const val EXTRA_ADD_TYPE = "com.pennywiseai.tracker.ADD_TYPE"
        const val EXTRA_ADD_DATE_TIME = "com.pennywiseai.tracker.ADD_DATE_TIME"
        const val EXTRA_ADD_SMS_ID = "com.pennywiseai.tracker.ADD_SMS_ID"

        /** Goal widgets (#914): open a goal, the Budgets screen, or "New goal" there. */
        const val EXTRA_OPEN_GOAL_ID = "com.pennywiseai.tracker.OPEN_GOAL_ID"
        // A trip's reminder opens that group.
        const val EXTRA_OPEN_GROUP_ID = "com.pennywiseai.tracker.OPEN_GROUP_ID"
        private const val KEY_LAUNCH_PENDING = "launch_request_pending"
        const val EXTRA_OPEN_BUDGETS = "com.pennywiseai.tracker.OPEN_BUDGETS"
        const val EXTRA_CREATE_GOAL = "com.pennywiseai.tracker.CREATE_GOAL"
        const val EXTRA_OPEN_SMS_CHECKUP = "com.pennywiseai.tracker.OPEN_SMS_CHECKUP"
        const val EXTRA_OPEN_BILLS = "com.pennywiseai.tracker.OPEN_BILLS"
        const val ACTION_OPEN_AI_FEATURES = "com.pennywiseai.tracker.ACTION_OPEN_AI_FEATURES"
        const val ACTION_OPEN_AI_ACCESS = "com.pennywiseai.tracker.ACTION_OPEN_AI_ACCESS"
        const val ACTION_OPEN_REIMBURSABLE = "com.pennywiseai.tracker.ACTION_OPEN_REIMBURSABLE"
        const val EXTRA_OPEN_REIMBURSABLE = "com.pennywiseai.tracker.OPEN_REIMBURSABLE"

        /**
         * Deep link that jumps straight to Add Transaction: `pennywise://add`.
         * The single entry point every quick-add surface routes through — the
         * QS tile, the launcher shortcut, and anything the user wires up
         * themselves (automation apps, an OEM gesture, a Pixel Quick Tap macro).
         */
        const val DEEP_LINK_SCHEME = com.pennywiseai.tracker.core.Constants.Brand.DEEP_LINK_SCHEME
        const val DEEP_LINK_HOST_ADD = "add"

        fun addDeepLink(): Uri = "$DEEP_LINK_SCHEME://$DEEP_LINK_HOST_ADD".toUri()

        private const val MAX_SHARED_TEXT = 1000
    }

    // Transaction ID to edit when launched from notification
    var editTransactionId by mutableStateOf<Long?>(null)
        private set
    var editTransactionOpenReimbursable by mutableStateOf(false)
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

    @Inject lateinit var appLockRepository: AppLockRepository
    @Inject lateinit var userPreferencesRepository: UserPreferencesRepository
    @Inject lateinit var smsScanManager: com.pennywiseai.tracker.data.manager.SmsScanManager
    @Inject lateinit var googleDriveOAuthManager: com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveOAuthManager
    @Inject lateinit var accountConnectionCoordinator: com.pennywiseai.tracker.email.data.AccountConnectionCoordinator

    private var isStatusBarHidden = false

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(newBase.withLatinDigits())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Install splash screen before super.onCreate(). Held until the hide-amounts
        // switch is read, so a hidden balance never flashes on a cold start.
        installSplashScreen().setKeepOnScreenCondition { !com.pennywiseai.tracker.utils.AmountPrivacy.loaded }

        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        // Always keep status bar visible
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.show(WindowInsetsCompat.Type.statusBars())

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
        if (savedInstanceState == null || savedInstanceState.getBoolean(KEY_LAUNCH_PENDING)) {
            handleEditIntent(intent)
            handleWidgetIntent(intent)
        }
        handleOAuthIntent(intent)

        val editCompleteCallback = {
            editTransactionId = null
            editTransactionOpenReimbursable = false
        }
        val addShortcutCallback = { openAddTransaction = null }
        val sharedTextCallback = { sharedText = null }

        registerQuickAddShortcut()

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
            val hideStatusBar by userPreferencesRepository.hideStatusBar.collectAsStateWithLifecycle(initialValue = isStatusBarHidden)
            androidx.compose.runtime.CompositionLocalProvider(
                com.pennywiseai.tracker.ui.effects.LocalHideStatusBar provides hideStatusBar
            ) {
                PennyWiseApp(
                    editTransactionId = editTransactionId,
                    editTransactionOpenReimbursable = editTransactionOpenReimbursable,
                    openAddTransaction = openAddTransaction,
                    onEditComplete = editCompleteCallback,
                    onAddTransactionShortcutHandled = addShortcutCallback,
                    sharedText = sharedText,
                    onSharedTextHandled = sharedTextCallback,
                    widgetDestination = widgetDestination,
                    onWidgetDestinationHandled = { widgetDestination = null }
                )
            }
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

    private fun applyStatusBarVisibility(hide: Boolean = false) {
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.show(WindowInsetsCompat.Type.statusBars())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyStatusBarVisibility(false)
        }
    }

    override fun onStart() {
        super.onStart()
        // Only once a scan has finished and SMS tracking is active (with initial auth done):
        // before that, onboarding owns the first scan.
        lifecycleScope.launch {
            if (userPreferencesRepository.getSmsTrackingEnabled() &&
                userPreferencesRepository.getHasCompletedSmsScanAuth() &&
                userPreferencesRepository.getLastScanTimestamp().first() != null
            ) {
                smsScanManager.catchUpOnForeground()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // If the user just came back from granting notification/battery access or changing SMS prefs,
        // refresh the tracking check-up widget immediately.
        com.pennywiseai.tracker.widget.WidgetRefresher.refreshTrackingCheckup(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(
            KEY_LAUNCH_PENDING,
            editTransactionId != null || openAddTransaction != null || sharedText != null || widgetDestination != null
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The intent a recreation reads again if its request is still pending.
        setIntent(intent)
        // Handle intent when activity is already running
        handleEditIntent(intent)
        handleWidgetIntent(intent)
        handleOAuthIntent(intent)
    }

    private fun handleOAuthIntent(intent: Intent?) {
        val data = intent?.data ?: return
        val matchesPackageScheme = data.scheme == BuildConfig.APPLICATION_ID && data.path == "/oauth2redirect"
        val matchesCustomScheme = (data.scheme == DEEP_LINK_SCHEME || data.scheme == com.pennywiseai.tracker.core.Constants.Brand.LEGACY_DEEP_LINK_SCHEME) &&
            (data.host == "oauth2redirect" || data.path == "/oauth2redirect")
        if (matchesPackageScheme || matchesCustomScheme) {
            val code = data.getQueryParameter("code")
            val state = data.getQueryParameter("state")
            if (!code.isNullOrBlank()) {
                lifecycleScope.launch {
                    val result = googleDriveOAuthManager.handleAuthorizationCode(code, state = state)
                    if (result.isSuccess) {
                        accountConnectionCoordinator.onGoogleOAuthConnected()
                        val email = googleDriveOAuthManager.getAccountEmail()
                        android.widget.Toast.makeText(
                            this@MainActivity,
                            if (!email.isNullOrBlank()) "Connected Google account ($email)" else "Connected Google account",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    } else {
                        android.widget.Toast.makeText(
                            this@MainActivity,
                            "Google sign-in failed: ${result.exceptionOrNull()?.message}",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    private fun handleWidgetIntent(intent: Intent?) {
        intent ?: return
        val goalId = intent.getLongExtra(EXTRA_OPEN_GOAL_ID, -1L)
        val groupId = intent.getLongExtra(EXTRA_OPEN_GROUP_ID, -1L)
        widgetDestination = when {
            intent.action == com.pennywiseai.tracker.email.idle.ImapIdleService.ACTION_OPEN_EMAIL_SYNC ->
                com.pennywiseai.tracker.navigation.EmailSync
            intent.action == ACTION_OPEN_AI_FEATURES ->
                com.pennywiseai.tracker.navigation.SettingsPage(com.pennywiseai.tracker.navigation.SettingsSection.AI)
            intent.action == ACTION_OPEN_AI_ACCESS ->
                com.pennywiseai.tracker.navigation.AiAccess
            intent.action == com.pennywiseai.tracker.worker.FinancialBrainNotificationDispatcher.ACTION_OPEN_FINANCIAL_BRAIN ||
                intent.getBooleanExtra(
                    com.pennywiseai.tracker.worker.FinancialBrainNotificationDispatcher.EXTRA_OPEN_FINANCIAL_BRAIN,
                    false
                ) -> com.pennywiseai.tracker.navigation.FinancialBrainEligibility
            intent.action == com.pennywiseai.tracker.worker.TagsReviewWorker.ACTION_OPEN_TAGS_REVIEW ||
                intent.getBooleanExtra(
                    com.pennywiseai.tracker.worker.TagsReviewWorker.EXTRA_OPEN_TAGS_REVIEW,
                    false
                ) -> com.pennywiseai.tracker.navigation.TagsReview(
                windowStartMillis = intent.getLongExtra(com.pennywiseai.tracker.worker.TagsReviewWorker.EXTRA_WINDOW_START_MILLIS, -1L),
                windowEndMillis = intent.getLongExtra(com.pennywiseai.tracker.worker.TagsReviewWorker.EXTRA_WINDOW_END_MILLIS, -1L)
            )
            goalId > 0 -> com.pennywiseai.tracker.navigation.GoalDetail(goalId)
            groupId > 0 -> com.pennywiseai.tracker.navigation.TransactionGroupDetail(groupId)
            intent.getBooleanExtra(EXTRA_OPEN_SMS_CHECKUP, false) ->
                com.pennywiseai.tracker.navigation.SmsCheckup
            intent.getBooleanExtra(EXTRA_OPEN_BILLS, false) ->
                com.pennywiseai.tracker.navigation.Subscriptions
            intent.getBooleanExtra(EXTRA_OPEN_UNRECOGNIZED, false) ->
                com.pennywiseai.tracker.navigation.UnrecognizedSms
            intent.getBooleanExtra(EXTRA_OPEN_BUDGETS, false) ->
                com.pennywiseai.tracker.navigation.BudgetGroups(
                    createGoal = intent.getBooleanExtra(EXTRA_CREATE_GOAL, false),
                    tapId = android.os.SystemClock.elapsedRealtime()
                )
            else -> return
        }
    }

    private fun handleEditIntent(intent: Intent?) {
        if (intent?.action == SmsBroadcastReceiver.ACTION_EDIT_TRANSACTION) {
            val transactionId = intent.getLongExtra(SmsBroadcastReceiver.EXTRA_TRANSACTION_ID, -1)
            if (transactionId != -1L) {
                editTransactionId = transactionId
                editTransactionOpenReimbursable = false
                // A tapped alert auto-cancels without a callback; recount the stack's header.
                SmsBroadcastReceiver.updateAlertGroup(this)
            }
        }
        if (intent?.action == ACTION_OPEN_REIMBURSABLE) {
            val transactionId = intent.getLongExtra(SmsBroadcastReceiver.EXTRA_TRANSACTION_ID, -1)
            if (transactionId != -1L) {
                editTransactionId = transactionId
                editTransactionOpenReimbursable = intent.getBooleanExtra(EXTRA_OPEN_REIMBURSABLE, true)
            }
        }
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            // Capped: it travels as a navigation argument and ends up as a note.
            sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.take(MAX_SHARED_TEXT)?.ifEmpty { null }
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_ADD_TRANSACTION, false) == true || intent.isAddDeepLink()) {
            openAddTransaction = com.pennywiseai.tracker.navigation.AddTransaction(
                amount = intent?.getStringExtra(EXTRA_ADD_AMOUNT),
                merchant = intent?.getStringExtra(EXTRA_ADD_MERCHANT),
                category = intent?.getStringExtra(EXTRA_ADD_CATEGORY),
                bankName = intent?.getStringExtra(EXTRA_ADD_BANK),
                accountLast4 = intent?.getStringExtra(EXTRA_ADD_LAST4),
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

    private fun Intent?.isAddDeepLink(): Boolean {
        val data = this?.data ?: return false
        return data.scheme == DEEP_LINK_SCHEME && data.host == DEEP_LINK_HOST_ADD
    }
}

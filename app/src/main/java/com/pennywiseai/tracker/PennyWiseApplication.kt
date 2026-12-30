package com.pennywiseai.tracker

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.StrictMode
import androidx.compose.material3.ComposeMaterial3Flags
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.glance.appwidget.updateAll
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.pennywiseai.tracker.data.database.entity.builtinKey
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.AppLockRepository
import com.pennywiseai.tracker.ui.icons.CategoryMapping
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.worker.WebhookSyncScheduler
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import android.content.res.Configuration as ResConfiguration

@HiltAndroidApp
class PennyWiseApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var appLockRepository: AppLockRepository

    @Inject
    lateinit var purchaseGateway: com.pennywiseai.tracker.billing.PurchaseGateway

    @Inject
    lateinit var userPreferencesRepository: UserPreferencesRepository

    @Inject
    lateinit var categoryRepository: com.pennywiseai.tracker.data.repository.CategoryRepository

    @Inject
    lateinit var scheduledFolderBackupScheduler: com.pennywiseai.tracker.worker.ScheduledFolderBackupScheduler

    @Inject
    lateinit var webhookSyncScheduler: WebhookSyncScheduler

    @Inject
    lateinit var goalRepository: com.pennywiseai.tracker.data.repository.GoalRepository

    @Inject
    lateinit var nextBillsWidgetChanges: com.pennywiseai.tracker.widget.NextBillsWidgetChanges

    // Lazy: building it opens SharedPreferences, which must not happen on the main thread.
    @Inject
    lateinit var safeToSpendWidgetLoader: dagger.Lazy<com.pennywiseai.tracker.widget.SafeToSpendWidgetLoader>

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var activityReferences = 0

    /**
     * Publicly accessible flag to check if the app is in the foreground.
     * Used by SmsBroadcastReceiver to determine whether to show notifications.
     */
    @Volatile
    var isAppInForeground: Boolean = false
        private set

    private val _backgrounded = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Emits each time the user leaves the app; a rotation stops the activity but isn't leaving. */
    val backgrounded: SharedFlow<Unit> = _backgrounded.asSharedFlow()

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate() {
        // Log-only, so main-thread I/O and leaks show in logcat without crashing a debug build.
        if (BuildConfig.DEBUG) {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork().penaltyLog().build()
            )
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder().detectLeakedClosableObjects().detectActivityLeaks().penaltyLog().build()
            )
        }
        // Opt into M3's fixed Snackbar layout (multi-line text aligns vertically); must precede any composition.
        ComposeMaterial3Flags.isSnackbarStylingFixEnabled = true
        super.onCreate()
        // Create CategoryMapping's snapshot-state map before any composition exists.
        // Left to its first use, it could be created after a composition's snapshot
        // was taken, and reading it inside that snapshot crashed with "Reading a
        // state that was created after the snapshot was taken" (Play vitals, 2.22.0).
        CategoryMapping.userStyles
        // Same for the hide-amounts switch, which every money format reads.
        AmountPrivacy.hidden
        // The weekend a last-working-day budget cycle rolls back over: the SIM country, kept once saved.
        com.pennywiseai.tracker.data.preferences.WeekendCountryStore.load(this)
        registerActivityLifecycleCallbacks(AppLockLifecycleObserver())
        registerActivityLifecycleCallbacks(com.pennywiseai.tracker.utils.LatinDigitsDefaultKeeper)
        lastLocales = resources.configuration.locales
        com.pennywiseai.tracker.utils.useLatinDigitsByDefault()

        // Re-arm the daily folder backup on process start when the user has it enabled,
        // so scheduled work survives reboots / app updates that clear WorkManager state.
        applicationScope.launch {
            if (userPreferencesRepository.isScheduledFolderBackupEnabled()) {
                scheduledFolderBackupScheduler.schedule()
            }
        }

        // Materialise recurring / scheduled manual (cash) transactions (#706):
        // a daily periodic run plus a one-shot catch-up now, so a device that was
        // off still creates anything that came due while it was down.
        // Off the main thread: the first WorkManager call initializes it, which a cold
        // start doesn't need to wait for.
        applicationScope.launch(Dispatchers.Default) {
            com.pennywiseai.tracker.worker.RecurringTransactionWorker.enqueuePeriodic(this@PennyWiseApplication)
            com.pennywiseai.tracker.worker.RecurringTransactionWorker.enqueueOneShotCatchUp(this@PennyWiseApplication)
            // "Bill due tomorrow" reminders, each morning at 9.
            com.pennywiseai.tracker.worker.BillReminderWorker.enqueuePeriodic(this@PennyWiseApplication)
        }
        // The evening recap is opt-in: scheduled only while its switch is on.
        applicationScope.launch {
            com.pennywiseai.tracker.worker.DailySummaryWorker.sync(
                this@PennyWiseApplication,
                userPreferencesRepository.dailySummaryEnabled.first()
            )
            com.pennywiseai.tracker.worker.WeeklySummaryWorker.sync(
                this@PennyWiseApplication,
                userPreferencesRepository.weeklySummaryEnabled.first()
            )
        }
        applicationScope.launch { webhookSyncScheduler.observeSchedule() }

        // Goal widgets (#914): one hook for every goal write (screens, Add to goal,
        // restore, a linked transaction edited or deleted) instead of one per call site.
        // ponytail: re-queries goals on any transactions-table write; cheap at goal-list sizes.
        applicationScope.launch {
            goalRepository.observeGoals().distinctUntilChanged().drop(1).collect {
                com.pennywiseai.tracker.widget.GoalWidgetUpdateWorker.enqueueOneShot(this@PennyWiseApplication)
            }
        }

        // Next bills widget: whatever changes the bills it lists (transactions also reach it
        // through WidgetRefresher).
        applicationScope.launch { nextBillsWidgetChanges.watch() }

        // Safe to spend widget: a balance, bill, budget, account or currency choice changed.
        applicationScope.launch(Dispatchers.Default) { safeToSpendWidgetLoader.get().watch() }

        // Challenge widget: a challenge started, given up, finished or moved on from in Plan,
        // or a scan's cursor moving past its days, which settles them (a scan that finds
        // nothing new refreshes no other widget).
        applicationScope.launch {
            combine(
                userPreferencesRepository.challenges,
                userPreferencesRepository.getLastScanTimestamp(),
                userPreferencesRepository.lastScanRecord.map { it?.owesFullWindow == true },
                ::Triple,
            ).distinctUntilChanged().drop(1).collect {
                com.pennywiseai.tracker.widget.ChallengeWidgetUpdateWorker.enqueueOneShot(this@PennyWiseApplication)
            }
        }

        // Keep CurrencyFormatter's number-format style in sync with the user's
        // preference. CurrencyFormatter is a stateless object used from non-Compose
        // contexts (widgets, workers) too, so we push the value into its @Volatile
        // field rather than relying on a Compose-collected state.
        applicationScope.launch {
            userPreferencesRepository.numberFormatStyle.collectLatest { style ->
                CurrencyFormatter.numberFormatStyle = style
            }
        }
        applicationScope.launch {
            userPreferencesRepository.isAmountHiddenEverywhere
                // Unreadable: keep amounts hidden, and don't hold the splash forever.
                .catch { emit(true) }
                .collectLatest { hidden ->
                    AmountPrivacy.hidden = hidden
                    AmountPrivacy.loaded = true
                }
        }
        AppDates.use24Hour = android.text.format.DateFormat.is24HourFormat(this)
        applicationScope.launch {
            userPreferencesRepository.dateFormatStyle.collectLatest { style ->
                AppDates.dateFormatStyle = style
            }
        }

        // Built-ins added after this install was seeded (Charity, Rent, …).
        applicationScope.launch {
            runCatching { categoryRepository.addMissingBuiltins() }
                .onFailure { android.util.Log.w("PennyWiseApp", "Adding new built-in categories failed", it) }
        }

        // Mirror user category styles (color + emoji/icon, #760) into CategoryMapping so
        // icon call sites outside ViewModels can render custom categories.
        applicationScope.launch {
            var shownOnWidgets: Map<String, Pair<String, String?>>? = null
            categoryRepository.getAllCategories().collectLatest { categories ->
                // The widgets keep each category's colour and icon in their snapshots:
                // redraw them when one changes, rather than at their next refresh.
                val visuals = categories.associate { it.name to (it.color to it.icon) }
                if (shownOnWidgets != null && shownOnWidgets != visuals) {
                    com.pennywiseai.tracker.widget.RecentTransactionsWidgetUpdateWorker.enqueueOneShot(this@PennyWiseApplication)
                    com.pennywiseai.tracker.widget.CategoryPieWidgetUpdateWorker.enqueueOneShot(this@PennyWiseApplication)
                }
                shownOnWidgets = visuals
                com.pennywiseai.tracker.data.database.entity.BuiltinCategoryNames.update(categories)
                val seedColors = com.pennywiseai.shared.data.bootstrap.DefaultCategoryData.ALL.associate { it.name to it.colorHex }
                val styles = categories.associate {
                    val key = it.builtinKey
                    it.name to CategoryMapping.UserStyle(
                        colorHex = it.color,
                        icon = it.icon,
                        builtinKey = key?.takeIf { k -> k != it.name },
                        // A built-in still on its seeded colour uses the palette; one the
                        // user recoloured (now possible, #823) uses theirs.
                        customColor = key == null || !it.color.equals(seedColors[key], ignoreCase = true),
                        isBuiltin = key == it.name
                    )
                }
                CategoryMapping.userStyles.keys.retainAll(styles.keys)
                CategoryMapping.userStyles.putAll(styles)
            }
        }
    }

    private var billingRefreshed = false

    /**
     * Billing-entitlement sync, once per process, the first time a screen
     * opens. Not in [onCreate]: the process also starts for an incoming SMS,
     * a bank notification, a worker or a widget, and connecting to Play
     * Billing there also queues the library's own usage logs for upload
     * (#881). Those starts don't need a fresh check — the cached entitlement
     * (DataStore) covers them. No-op on F-Droid. A failure keeps the cache.
     */
    private fun refreshBillingOnce() {
        if (billingRefreshed) return
        billingRefreshed = true
        applicationScope.launch {
            try {
                purchaseGateway.refresh()
            } catch (e: Exception) {
                android.util.Log.w("PennyWiseApp", "Initial billing refresh failed: ${e.message}", e)
            }
        }
    }

    private var lastLocales: android.os.LocaleList? = null

    // Widgets bake translated text into their stored snapshots, so rebuild them
    // when the device or per-app language changes.
    override fun onConfigurationChanged(newConfig: ResConfiguration) {
        super.onConfigurationChanged(newConfig)
        com.pennywiseai.tracker.utils.useLatinDigitsByDefault()
        val locales = newConfig.locales
        if (lastLocales != null && locales != lastLocales) {
            com.pennywiseai.tracker.widget.WidgetLanguageChanges.value++
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(this)
            // The cash button has no snapshot or worker; redraw its label directly.
            applicationScope.launch { com.pennywiseai.tracker.widget.AddTransactionWidget().updateAll(this@PennyWiseApplication) }
        }
        lastLocales = locales
    }

    /**
     * Lifecycle observer to track app foreground/background state
     * This is used to trigger app lock when app returns from background
     */
    private inner class AppLockLifecycleObserver : ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}

        override fun onActivityStarted(activity: Activity) {
            activityReferences++
            if (!isAppInForeground) {
                // App came to foreground
                isAppInForeground = true
                refreshBillingOnce()
            }
        }

        override fun onActivityResumed(activity: Activity) {}

        override fun onActivityPaused(activity: Activity) {}

        override fun onActivityStopped(activity: Activity) {
            activityReferences--
            if (activityReferences == 0) {
                // App went to background
                isAppInForeground = false
                // Ends the unlock and starts the lock timeout. A rotation stops
                // the only activity too, but the user never left.
                if (!activity.isChangingConfigurations) {
                    _backgrounded.tryEmit(Unit)
                    appLockRepository.onAppBackgrounded()?.let { leftAt ->
                        applicationScope.launch { appLockRepository.recordLeftAt(leftAt) }
                    }
                }
            }
        }

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

        override fun onActivityDestroyed(activity: Activity) {}
    }
}

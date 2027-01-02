package com.pennywiseai.tracker

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import com.pennywiseai.tracker.data.preferences.AccentColor
import com.pennywiseai.tracker.data.preferences.AppFont
import com.pennywiseai.tracker.data.preferences.ThemeStyle
import com.pennywiseai.tracker.navigation.AppLock
import com.pennywiseai.tracker.navigation.BudgetGroups
import com.pennywiseai.tracker.navigation.Home
import com.pennywiseai.tracker.navigation.OnBoarding
import com.pennywiseai.tracker.navigation.PennyWiseNavHost
import com.pennywiseai.tracker.navigation.Plan
import com.pennywiseai.tracker.navigation.navigate
import com.pennywiseai.tracker.presentation.applock.AppLockViewModel
import com.pennywiseai.tracker.ui.ShakeToHideAmounts
import com.pennywiseai.tracker.ui.animations.ThemeReveal
import com.pennywiseai.tracker.ui.components.AmountBarScreenHost
import com.pennywiseai.tracker.ui.theme.PennyWiseTheme
import com.pennywiseai.tracker.ui.viewmodel.ThemeViewModel
import com.pennywiseai.tracker.widget.WidgetRefresher

@Composable
fun PennyWiseApp(
    themeViewModel: ThemeViewModel? = null,
    appLockViewModel: AppLockViewModel? = null,
    editTransactionId: Long? = null,
    openAddTransaction: com.pennywiseai.tracker.navigation.AddTransaction? = null,
    onEditComplete: (() -> Unit)? = null,
    onAddTransactionShortcutHandled: (() -> Unit)? = null,
    sharedText: String? = null,
    onSharedTextHandled: (() -> Unit)? = null,
    widgetDestination: NavKey? = null,
    onWidgetDestinationHandled: (() -> Unit)? = null,
    openChat: Long? = null,
    onOpenChatHandled: (() -> Unit)? = null,
    updateReady: Boolean = false,
    onUpdateCheck: (stillSafe: () -> Boolean) -> Unit = {},
    onUpdateRestart: () -> Unit = {},
    onUpdateLater: () -> Unit = {}
) {
    val owner = androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner.current ?: error("No ViewModelStoreOwner")
    val actualThemeViewModel: ThemeViewModel = themeViewModel ?: hiltViewModel(viewModelStoreOwner = owner, key = null)
    val actualAppLockViewModel: AppLockViewModel = appLockViewModel ?: hiltViewModel(viewModelStoreOwner = owner, key = null)

    val themeUiState by actualThemeViewModel.themeUiState.collectAsStateWithLifecycle()
    val appLockUiState by actualAppLockViewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val darkTheme = themeUiState.isDarkTheme ?: isSystemInDarkTheme()

    val lifecycleOwner = LocalLifecycleOwner.current

    // Observe lifecycle events and refresh lock state when app comes back from background
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            // On start, not resume: until it runs the screen stays covered
            // (coverForLock), and a split-screen half can start without resuming.
            if (event == Lifecycle.Event.ON_START) {
                actualAppLockViewModel.refreshLockState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Wait for preferences to load before deciding start destination
    if (themeUiState.isLoading) {
        return
    }

    // Migrate existing users: if they already have SMS permission from the old flow,
    // auto-complete onboarding so they aren't forced through it on update
    LaunchedEffect(themeUiState.hasCompletedOnboarding) {
        if (!themeUiState.hasCompletedOnboarding) {
            val hasSmsPermission = ContextCompat.checkSelfPermission(
                context, Manifest.permission.READ_SMS
            ) == PackageManager.PERMISSION_GRANTED
            if (hasSmsPermission) {
                actualThemeViewModel.markOnboardingCompleted()
            }
        }
    }

    // Start destination from the loaded preferences; only used when there's no
    // saved back stack (first launch, not a config change or process death).
    val backStack = rememberNavBackStack(
        if (themeUiState.hasCompletedOnboarding) Home else OnBoarding
    )

    // Observe lock state changes and navigate to lock screen if needed.
    // On top of the current screen, which unlocking returns to: with "Immediately"
    // this runs after every trip out of the app (a file picker, the camera), and
    // the screen and its pending result have to survive it. Back can't leave it.
    val showLockScreen = {
        backStack.navigate(AppLock)
    }
    LaunchedEffect(appLockUiState.isLocked, appLockUiState.isLockEnabled) {
        if (appLockUiState.isLocked && appLockUiState.isLockEnabled &&
            backStack.lastOrNull() != AppLock
        ) {
            showLockScreen()
        }
    }

    // Every outside entry point — notification and Recent-widget transaction taps,
    // the Add widget/shortcut, "Share to PennyWise", goal widget taps (#914) and a
    // question said to the quick add mic —
    // opens a screen with private data, so they all wait for onboarding and an
    // unlocked app (see NavigateWhenUnlocked).
    val currentRoute = backStack.lastOrNull()
    NavigateWhenUnlocked(
        request = editTransactionId,
        onboarded = themeUiState.hasCompletedOnboarding,
        lock = appLockUiState,
        currentRoute = currentRoute,
        refreshLock = actualAppLockViewModel::refreshLockState,
        showLockScreen = showLockScreen,
    ) { transactionId ->
        backStack.navigate(com.pennywiseai.tracker.navigation.TransactionDetail(transactionId))
        // Consume now, or leaving the detail screen would re-run this and reopen it.
        onEditComplete?.invoke()
    }
    NavigateWhenUnlocked(
        request = openAddTransaction,
        onboarded = themeUiState.hasCompletedOnboarding,
        lock = appLockUiState,
        currentRoute = currentRoute,
        refreshLock = actualAppLockViewModel::refreshLockState,
        showLockScreen = showLockScreen,
    ) { add ->
        backStack.navigate(add)
        onAddTransactionShortcutHandled?.invoke()
    }
    NavigateWhenUnlocked(
        request = sharedText,
        onboarded = themeUiState.hasCompletedOnboarding,
        lock = appLockUiState,
        currentRoute = currentRoute,
        refreshLock = actualAppLockViewModel::refreshLockState,
        showLockScreen = showLockScreen,
    ) { text ->
        // The newest share replaces an earlier share's form: Back must not show the old draft (#1687).
        backStack.removeAll { it is com.pennywiseai.tracker.navigation.AddTransaction && it.sharedText != null }
        backStack.add(com.pennywiseai.tracker.navigation.AddTransaction(sharedText = text))
        onSharedTextHandled?.invoke()
    }
    var widgetTab by remember { mutableStateOf<NavKey?>(null) }
    NavigateWhenUnlocked(
        request = widgetDestination,
        onboarded = themeUiState.hasCompletedOnboarding,
        lock = appLockUiState,
        currentRoute = currentRoute,
        refreshLock = actualAppLockViewModel::refreshLockState,
        showLockScreen = showLockScreen,
    ) { destination ->
        // Home is under everything: a screen over it (an unsaved edit) stays, and going back lands on Home's tab.
        if (destination == Home) {
            widgetTab = destination
            onWidgetDestinationHandled?.invoke()
            return@NavigateWhenUnlocked
        }
        if (destination is Plan && backStack.lastOrNull() == Home) {
            widgetTab = destination.copy(request = System.nanoTime())
            onWidgetDestinationHandled?.invoke()
            return@NavigateWhenUnlocked
        }
        // A widget opened over an editor leaves the editor on the back stack.
        val target = if (destination is Plan) BudgetGroups() else destination
        // Replace the same kind of screen only when it's on top, so a repeated "+"
        // starts New goal again; anything under it (an unsaved edit) stays.
        val top = backStack.lastOrNull()
        if (top != null && top::class == target::class) {
            backStack[backStack.lastIndex] = target
        } else {
            backStack.add(target)
        }
        onWidgetDestinationHandled?.invoke()
    }
    var toldChatWaits by remember(openChat) { mutableStateOf(false) }
    NavigateWhenUnlocked(
        request = openChat,
        onboarded = themeUiState.hasCompletedOnboarding,
        lock = appLockUiState,
        currentRoute = currentRoute,
        refreshLock = actualAppLockViewModel::refreshLockState,
        showLockScreen = showLockScreen,
    ) {
        // Chat is a tab on Home, which switches to it (MainScreen). Only from Home itself:
        // a screen above it (an unsaved edit) stays, and this waits until the user is back.
        if (backStack.lastOrNull() == Home) {
            onOpenChatHandled?.invoke()
        } else if (!toldChatWaits) {
            toldChatWaits = true
            android.widget.Toast.makeText(context, R.string.chat_draft_after_screen, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    // Shake to hide / show amounts (opt-in in Settings), only while unlocked: a shake
    // on the lock screen, or on the old screen in the moment before a resume's lock
    // check sends us there, would change what shows (widgets too) before anyone
    // authenticated. So after each resume, wait for a fresh lock check; if it says
    // locked, wait for the lock screen to be passed (isLocked can stay true after an
    // "Immediately" unlock, see NavigateWhenUnlocked).
    // A pass counts until the app locks again, so it resets when isLocked turns true,
    // not on every resume: after an "Immediately" unlock isLocked never changes, the
    // lock screen doesn't come back, and a reset on resume would leave shake off.
    val onLockScreen = currentRoute == AppLock
    var lockChecksAtResume by remember { mutableIntStateOf(Int.MAX_VALUE) }
    var passedLockScreen by remember(appLockUiState.isLocked && appLockUiState.isLockEnabled) {
        mutableStateOf(false)
    }
    LifecycleResumeEffect(Unit) {
        lockChecksAtResume = appLockUiState.checks
        // Ask for that check ourselves: on a cold start the resume's own check can
        // finish before this composes (themeUiState loads first), leaving none to wait for.
        actualAppLockViewModel.refreshLockState()
        onPauseOrDispose { }
    }
    SideEffect { if (onLockScreen) passedLockScreen = true }
    // A check also runs on every resume with the lock off, and isLockEnabled is only
    // real once one has come in.
    val unlocked = appLockUiState.checks > lockChecksAtResume &&
        (!appLockUiState.isLockEnabled || !appLockUiState.isLocked || passedLockScreen)
    ShakeToHideAmounts(
        active = themeUiState.hasCompletedOnboarding && currentRoute != null && !onLockScreen && unlocked,
        viewModel = hiltViewModel(viewModelStoreOwner = owner, key = null)
    )

    // Keep widgets current when app launches (covers upgrades/installs with existing widgets)
    LaunchedEffect(Unit) {
        WidgetRefresher.refreshTransactionWidgets(context.applicationContext)
    }

    val covered = with(appLockUiState) {
        coverForLock(checks, isLockEnabled, isLocked, unlockedOnScreen, onLockScreen)
    }

    // Play's update sheet and the restart dialog wait for Home's first screen: not over
    // onboarding, the lock screen, another tab, or a form or sheet (Restart would lose it).
    // Re-checked on each return to Home and each resume: keyed by the resume too, since a
    // fast lock check can bring `unlocked` back before Compose ever sees it drop. The
    // manager keeps a version from being offered twice. Play answers asynchronously, so
    // the manager asks again before it opens the sheet, in case the user has left Home.
    var homeOnTop by remember { mutableStateOf(false) }
    val updateSafe = themeUiState.hasCompletedOnboarding && currentRoute == Home && homeOnTop && unlocked && !covered
    val updateSafeNow by rememberUpdatedState(updateSafe)
    LaunchedEffect(updateSafe, lockChecksAtResume) { if (updateSafe) onUpdateCheck { updateSafeNow } }

    val look = Look(
        darkTheme = darkTheme,
        dynamicColor = themeUiState.isDynamicColorEnabled,
        themeStyle = themeUiState.themeStyle,
        accentColor = themeUiState.accentColor,
        isAmoledMode = themeUiState.isAmoledMode,
        appFont = themeUiState.appFont,
    )
    // The cover is drawn under the reveal's still, so no reveal runs while it's up.
    ThemeReveal(look, enabled = !covered) { shown, statusBars, navBars ->
        PennyWiseTheme(
            darkTheme = shown.darkTheme,
            // The old look's still covers each bar until the circle passes it.
            darkStatusBars = statusBars.darkTheme,
            darkNavigationBars = navBars.darkTheme,
            dynamicColor = shown.dynamicColor,
            themeStyle = shown.themeStyle,
            accentColor = shown.accentColor,
            isAmoledMode = shown.isAmoledMode,
            appFont = shown.appFont,
            blurEffects = themeUiState.blurEffectsEnabled,
            redSpending = themeUiState.redSpending
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    // Sideways, the camera cutout and the 3-button bar sit at the screen's sides. Kept
                    // clear here once for every screen; top and bottom stay each screen's own.
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            ) {
                // + − × ÷ = on the keyboard for every amount field on a screen.
                AmountBarScreenHost {
                    PennyWiseNavHost(
                        backStack = backStack,
                        // Out of the accessibility tree too, or TalkBack reads what the cover hides.
                        modifier = if (covered) Modifier.clearAndSetSemantics { } else Modifier,
                        onEditComplete = onEditComplete ?: {},
                        widgetTab = widgetTab,
                        onWidgetTabHandled = { widgetTab = null },
                        onHomeOnTopChange = { homeOnTop = it }
                    )
                }
                // A Play update finished downloading. A dialog, so it can't queue Home's Undo snackbar.
                if (updateReady && updateSafe) {
                    AlertDialog(
                        onDismissRequest = onUpdateLater,
                        // Back is "Later"; a stray tap outside isn't.
                        properties = DialogProperties(dismissOnClickOutside = false),
                        title = { Text(stringResource(R.string.update_ready_title)) },
                        text = { Text(stringResource(R.string.update_ready_body)) },
                        confirmButton = {
                            TextButton(onClick = onUpdateRestart, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(R.string.update_restart))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = onUpdateLater, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(R.string.update_later))
                            }
                        }
                    )
                }
                if (covered) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background)
                            // Swallow touches meant for the screen it hides.
                            .pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                                }
                            }
                    )
                }
            }
        }
    }
}

/** What [ThemeReveal] spreads: everything that changes how the whole app looks. */
private data class Look(
    val darkTheme: Boolean,
    val dynamicColor: Boolean,
    val themeStyle: ThemeStyle,
    val accentColor: AccentColor,
    val isAmoledMode: Boolean,
    val appFont: AppFont,
)

/**
 * Whether to hide the app behind a plain cover. The lock screen is pushed only
 * once a check has run on return (or at launch), so until then, and while
 * locked with the lock screen not up yet, the screen under it would show: on a
 * return past the timeout, over half a second of it. So with App Lock on,
 * nothing but the lock screen shows unless the app is unlocked on screen, and
 * nothing at all before the first check says whether the lock is on.
 */
internal fun coverForLock(
    checks: Int,
    isLockEnabled: Boolean,
    isLocked: Boolean,
    unlockedOnScreen: Boolean,
    onLockScreen: Boolean
): Boolean = !onLockScreen && (checks == 0 || (isLockEnabled && (isLocked || !unlockedOnScreen)))

/**
 * Runs [navigate] for [request] once onboarding is done and the app is unlocked,
 * so the screen never shows above the lock screen or skips setup. The lock state
 * must come from a check that ran *after* the request arrived (the resume re-check
 * can still be pending), and the lock screen must have navigated away, otherwise
 * its unlock/lock navigation would pop the new screen. The effect re-runs as each
 * of these settles.
 *
 * Passing through the lock screen also counts as unlocked: it can only be left by
 * authenticating (back is blocked), while [lock] (the activity's view model, not
 * the lock screen's) can still say locked for a moment after it closes. When a
 * fresh check says locked and the lock screen isn't showing, this shows it
 * ([showLockScreen]) rather than waiting for the lock-state effect, which only
 * runs when `isLocked` changes.
 */
@Composable
private fun <T : Any> NavigateWhenUnlocked(
    request: T?,
    onboarded: Boolean,
    lock: com.pennywiseai.tracker.presentation.applock.AppLockUiState,
    currentRoute: NavKey?,
    refreshLock: () -> Unit,
    showLockScreen: () -> Unit,
    navigate: (T) -> Unit,
) {
    val checksAtRequest = remember(request) { lock.checks }
    var passedLockScreen by remember(request) { mutableStateOf(false) }
    // Guarantee a lock check after that baseline: on a cold start the startup
    // checks can finish before this composes (themeUiState loads first), and no
    // other check would follow, leaving the request pending forever.
    LaunchedEffect(request) {
        if (request != null) refreshLock()
    }
    LaunchedEffect(request, onboarded, lock.checks, lock.isLocked, currentRoute) {
        val pending = request ?: return@LaunchedEffect
        val onLockScreen = currentRoute == AppLock
        if (onLockScreen) passedLockScreen = true
        if (!onboarded || lock.checks <= checksAtRequest || currentRoute == null || onLockScreen) return@LaunchedEffect
        val ready = !lock.isLocked || passedLockScreen
        if (ready) navigate(pending) else showLockScreen()
    }
}

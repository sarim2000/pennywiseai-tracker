// S1 spike code: the app frame — per-tab Navigation 3 back stacks, the native
// chrome bridge and the app-level settings. Replaced by core/navigation's shared
// MainScreen frame (M7.1) and the feature modules (M8).
package com.pennywiseai.ios.spike

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.Scene
import androidx.navigation3.ui.NavDisplay
import androidx.navigation3.ui.defaultPopTransitionSpec
import androidx.navigation3.ui.defaultPredictivePopTransitionSpec
import androidx.navigation3.ui.defaultTransitionSpec
import com.pennywiseai.ios.ChromeEvent
import com.pennywiseai.ios.DockedAction
import com.pennywiseai.ios.NavChromeBridge
import com.pennywiseai.ios.NavChromeState
import com.pennywiseai.ios.RootTab
import platform.Foundation.NSUserDefaults

/** The app-level choices the spike lets you flip; the native chrome follows them. */
internal class SpikeSettings(
    val themeMode: ThemeMode,
    val setThemeMode: (ThemeMode) -> Unit,
    val rtl: Boolean,
    val setRtl: (Boolean) -> Unit,
    /** Android's "hide Ask" setting: the docked action then takes Ask's slot. */
    val askVisible: Boolean,
    val setAskVisible: (Boolean) -> Unit,
    /** Disposes the whole UI and builds it again from saved state (back stacks included). */
    val recreate: () -> Unit,
    val restoreCount: Int,
)

internal val LocalSpikeSettings = staticCompositionLocalOf<SpikeSettings> { error("No SpikeSettings") }

/** What the native bar covers at the bottom; scrollables add it to their bottom padding. */
internal val LocalBottomBarInset = staticCompositionLocalOf { 0.dp }

/**
 * Launch arguments for scripted checks, e.g. `-pwTheme light|dark|amoled -pwRtl YES -pwHideAsk YES`
 * (UserDefaults' argument domain).
 */
private fun launchThemeMode(): ThemeMode =
    when (NSUserDefaults.standardUserDefaults.stringForKey("pwTheme")) {
        "light" -> ThemeMode.Light
        "dark" -> ThemeMode.Dark
        "amoled" -> ThemeMode.Amoled
        else -> ThemeMode.System
    }

private fun launchRtl(): Boolean = NSUserDefaults.standardUserDefaults.boolForKey("pwRtl")

private fun launchAskVisible(): Boolean = !NSUserDefaults.standardUserDefaults.boolForKey("pwHideAsk")

@Composable
fun SpikeApp(chrome: NavChromeBridge) {
    var themeMode by rememberSaveable { mutableStateOf(launchThemeMode()) }
    var rtl by rememberSaveable { mutableStateOf(launchRtl()) }
    var askVisible by rememberSaveable { mutableStateOf(launchAskVisible()) }
    var shown by remember { mutableStateOf(true) }
    var restoreCount by remember { mutableIntStateOf(0) }
    val holder = rememberSaveableStateHolder()
    val dark = resolveDark(themeMode)
    val settings = SpikeSettings(
        themeMode = themeMode,
        setThemeMode = { themeMode = it },
        rtl = rtl,
        setRtl = { rtl = it },
        askVisible = askVisible,
        setAskVisible = { askVisible = it },
        recreate = { shown = false },
        restoreCount = restoreCount,
    )
    CompositionLocalProvider(
        LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
        LocalSpikeSettings provides settings,
    ) {
        SpikeTheme(dark = dark, amoled = themeMode == ThemeMode.Amoled) {
            // A Surface, not a background: it also sets the content colour for the dark theme.
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                if (shown) {
                    // Leaving composition saves the shell's state through the
                    // explicit SavedStateConfiguration; coming back restores it.
                    holder.SaveableStateProvider("shell") { SpikeShell(chrome, dark, rtl, askVisible) }
                } else {
                    LaunchedEffect(Unit) {
                        restoreCount++
                        shown = true
                    }
                }
            }
        }
    }
}

private fun dockedActionOf(tab: RootTab): DockedAction? = when (tab) {
    RootTab.Home, RootTab.Transactions -> DockedAction("plus", "Add transaction")
    RootTab.Plan -> DockedAction("plus", "Add budget")
    RootTab.Insights -> null
}

private fun NavBackStack<NavKey>.popToRoot() {
    while (size > 1) removeAt(lastIndex)
}

@Composable
private fun SpikeShell(chrome: NavChromeBridge, dark: Boolean, rtl: Boolean, askVisible: Boolean) {
    val stacks = RootTab.entries.associateWith { tab ->
        key(tab) { rememberNavBackStack(SpikeSavedStateConfiguration, rootKeyOf(tab)) }
    }
    val chatStack = rememberNavBackStack(SpikeSavedStateConfiguration, ChatKey)
    var currentTab by rememberSaveable { mutableStateOf(RootTab.Home) }
    var askOpen by rememberSaveable { mutableStateOf(false) }
    var sheetOpen by rememberSaveable { mutableStateOf(false) }
    var dialogOpen by rememberSaveable { mutableStateOf(false) }
    val barInset by chrome.bottomBarInset.collectAsState()

    val activeStack = if (askOpen) chatStack else stacks.getValue(currentTab)
    val onRoot = activeStack.lastOrNull() in rootKeys

    fun back() {
        when {
            activeStack.size > 1 -> activeStack.removeAt(activeStack.lastIndex)
            askOpen -> askOpen = false
            currentTab != RootTab.Home -> currentTab = RootTab.Home
        }
    }

    val primary = MaterialTheme.colorScheme.primary.toArgb()
    val modalVisible = sheetOpen || dialogOpen
    SideEffect {
        chrome.publish(
            NavChromeState(
                tab = if (onRoot) currentTab else null,
                dockedAction = if (askOpen) null else dockedActionOf(currentTab),
                askVisible = askVisible,
                askSelected = askOpen,
                primaryArgb = primary,
                isDark = dark,
                isRtl = rtl,
                modalVisible = modalVisible,
            ),
        )
    }

    LaunchedEffect(chrome) {
        chrome.events.collect { event ->
            when (event) {
                is ChromeEvent.SelectTab -> {
                    if (!askOpen && event.tab == currentTab) {
                        stacks.getValue(event.tab).popToRoot()
                    }
                    askOpen = false
                    currentTab = event.tab
                }
                ChromeEvent.Ask -> askOpen = !askOpen
                ChromeEvent.DockedAction -> when (currentTab) {
                    RootTab.Plan -> dialogOpen = true
                    else -> sheetOpen = true
                }
            }
        }
    }

    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomInset = if (onRoot && barInset > 0f) barInset.dp else navInset
    val push: (NavKey) -> Unit = { activeStack.add(it) }

    val provider: (NavKey) -> NavEntry<NavKey> = entryProvider {
        entry<HomeKey> {
            HomeScreen(
                onOpenTransaction = { push(TransactionDetailKey(it)) },
                onOpenSettings = { push(SettingsKey) },
            )
        }
        entry<TransactionsKey> {
            TransactionsScreen(
                onOpenTransaction = { push(TransactionDetailKey(it)) },
                onOpenSettings = { push(SettingsKey) },
            )
        }
        entry<PlanKey> { PlanScreen(onOpenSettings = { push(SettingsKey) }, onAddBudget = { dialogOpen = true }) }
        entry<InsightsKey> { ShowcaseScreen(onOpenSettings = { push(SettingsKey) }) }
        entry<ChatKey> { ChatScreen() }
        entry<TransactionDetailKey> { key -> TransactionDetailScreen(id = key.id, onBack = ::back) }
        entry<SettingsKey> { SettingsScreen(onBack = ::back) }
    }

    val decorated = RootTab.entries.associateWith { tab ->
        key(tab) {
            rememberDecoratedNavEntries(
                stacks.getValue(tab),
                listOf(rememberSaveableStateHolderNavEntryDecorator()),
                provider,
            )
        }
    }
    val chatEntries = rememberDecoratedNavEntries(
        chatStack,
        listOf(rememberSaveableStateHolderNavEntryDecorator()),
        provider,
    )
    // Home stays underneath, as on Android: back from another tab's root lands there.
    val shown = decorated.getValue(RootTab.Home) +
        (if (currentTab == RootTab.Home) emptyList() else decorated.getValue(currentTab)) +
        (if (askOpen) chatEntries else emptyList())

    CompositionLocalProvider(LocalBottomBarInset provides bottomInset) {
        NavDisplay(
            entries = shown,
            onBack = ::back,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { tabAwareTransition(initialState, targetState, defaultTransitionSpec<NavKey>()) },
            popTransitionSpec = { tabAwareTransition(initialState, targetState, defaultPopTransitionSpec<NavKey>()) },
            predictivePopTransitionSpec = { edge ->
                val spec = defaultPredictivePopTransitionSpec<NavKey>()
                spec(edge)
            },
        )
    }

    if (sheetOpen) AddTransactionSheet(onDismiss = { sheetOpen = false })
    if (dialogOpen) {
        AlertDialog(
            onDismissRequest = { dialogOpen = false },
            title = { Text("Add budget") },
            text = { Text("A Compose dialog over the native tab bar.") },
            confirmButton = { TextButton(onClick = { dialogOpen = false }) { Text("Done") } },
        )
    }
}

/** Switching between tab roots fades through; pushes and pops keep the platform slide. */
private fun androidx.compose.animation.AnimatedContentTransitionScope<Scene<NavKey>>.tabAwareTransition(
    initial: Scene<NavKey>,
    target: Scene<NavKey>,
    fallback: androidx.compose.animation.AnimatedContentTransitionScope<Scene<NavKey>>.() -> ContentTransform,
): ContentTransform {
    val from = initial.entries.lastOrNull()?.contentKey
    val to = target.entries.lastOrNull()?.contentKey
    val roots = rootKeys.map { it.toString() }
    return if (from in roots && to in roots) {
        fadeIn(tween(150)) togetherWith fadeOut(tween(150))
    } else {
        fallback()
    }
}

/** Padding for a tab root's scrollable: the top safe area, and the native bar at the bottom. */
@Composable
internal fun tabContentPadding(): PaddingValues {
    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val direction = LocalLayoutDirection.current
    return PaddingValues(
        start = safe.calculateStartPadding(direction) + SpikeSpacing.screenHorizontal,
        end = safe.calculateEndPadding(direction) + SpikeSpacing.screenHorizontal,
        top = safe.calculateTopPadding(),
        bottom = LocalBottomBarInset.current + SpikeSpacing.lg,
    )
}

@Composable
internal fun ChoiceChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(selected = selected, onClick = onClick, label = { Text(label) })
}

@Composable
internal fun SpikeTopBar(title: String, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val safeTop: Dp = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    Row(
        modifier = modifier.fillMaxWidth().padding(top = safeTop, bottom = SpikeSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpikeSpacing.sm),
    ) {
        IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Back" }) {
            Text(
                text = if (LocalLayoutDirection.current == LayoutDirection.Rtl) "→" else "←",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.clearAndSetSemantics { },
            )
        }
        Text(title, style = MaterialTheme.typography.titleLarge)
    }
}

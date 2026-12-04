package com.pennywiseai.ios

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The root tabs, in Android's order. The native bar shows one item per entry. */
enum class RootTab { Home, Transactions, Plan, Insights }

/** The current tab's primary action, docked next to Ask: an SF Symbol name and its VoiceOver label. */
data class DockedAction(val iconName: String, val accessibilityLabel: String)

/**
 * Everything the native chrome draws, pushed from Compose. [tab] is null on a
 * pushed screen, which hides the bar, Ask and the docked action.
 */
data class NavChromeState(
    val tab: RootTab? = RootTab.Home,
    val dockedAction: DockedAction? = null,
    val askVisible: Boolean = true,
    /** Ask's screen is open: no tab item is selected and Ask is drawn prominent. */
    val askSelected: Boolean = false,
    /** The app theme's `primary`, as ARGB. */
    val primaryArgb: Int = 0,
    /** The app's own light/dark choice, not the system's. */
    val isDark: Boolean = false,
    val isRtl: Boolean = false,
    /** A Compose sheet or dialog is up: the chrome steps aside (see the S1 spike doc). */
    val modalVisible: Boolean = false,
) {
    /** [tab]'s index in [RootTab], or -1 when the bar is hidden. */
    val tabIndex: Int get() = tab?.ordinal ?: -1
}

/** Stops an [NavChromeBridge.observe] subscription. */
interface Cancellable {
    fun cancel()
}

internal sealed interface ChromeEvent {
    data class SelectTab(val tab: RootTab) : ChromeEvent
    data object Ask : ChromeEvent
    data object DockedAction : ChromeEvent
}

/**
 * The contract between the shared Compose UI and the native iOS tab bar
 * overlay. Compose owns navigation and theme and publishes [state]; Swift draws
 * the bar, reports taps back through [selectTab], [onAsk] and [onDockedAction],
 * and reports the height the bar covers through [setBottomBarInset].
 *
 * Main thread only: Swift calls it from UIKit, and [observe] delivers on the
 * main queue.
 */
class NavChromeBridge {
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(NavChromeState())
    private val mutableCurrentTab = MutableStateFlow<RootTab?>(RootTab.Home)
    private val mutableBottomBarInset = MutableStateFlow(0f)
    private val mutableEvents = MutableSharedFlow<ChromeEvent>(extraBufferCapacity = 16)

    val state: StateFlow<NavChromeState> = mutableState.asStateFlow()

    /** The selected root tab; null on a pushed screen. */
    val currentTab: StateFlow<RootTab?> = mutableCurrentTab.asStateFlow()

    /** Points the native bar covers at the bottom (bar plus safe area); 0 while hidden. */
    val bottomBarInset: StateFlow<Float> = mutableBottomBarInset.asStateFlow()

    internal val events: SharedFlow<ChromeEvent> = mutableEvents.asSharedFlow()

    /**
     * Calls [onChange] with the current state right away, then on every change,
     * on the main thread, until the returned handle is cancelled.
     */
    fun observe(onChange: (NavChromeState) -> Unit): Cancellable {
        val job = mainScope.launch { mutableState.collect { onChange(it) } }
        return object : Cancellable {
            override fun cancel() = job.cancel()
        }
    }

    fun selectTab(index: Int) {
        RootTab.entries.getOrNull(index)?.let { mutableEvents.tryEmit(ChromeEvent.SelectTab(it)) }
    }

    fun onAsk() {
        mutableEvents.tryEmit(ChromeEvent.Ask)
    }

    fun onDockedAction() {
        mutableEvents.tryEmit(ChromeEvent.DockedAction)
    }

    fun setBottomBarInset(points: Float) {
        mutableBottomBarInset.value = points
    }

    internal fun publish(state: NavChromeState) {
        mutableState.value = state
        mutableCurrentTab.value = state.tab
    }
}

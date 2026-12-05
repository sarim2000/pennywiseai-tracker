// S1 spike code: a Settings-like list of 100 native switches, with a frame-time
// recorder for the scroll measurements in docs/spikes/s1-ios-shell.md.
package com.pennywiseai.ios.spike

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.ceil

private const val SECTIONS = 5
private const val ROWS_PER_SECTION = 20

/** Frame-to-frame intervals, in ms, recorded while a scroll runs. */
internal class FrameStats {
    private val deltas = mutableListOf<Double>()

    fun add(ms: Double) {
        deltas += ms
    }

    fun clear() = deltas.clear()

    fun summary(): String {
        if (deltas.isEmpty()) return "No frames recorded yet"
        val sorted = deltas.sorted()
        fun pct(p: Double) = sorted[(ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)]
        val slow = deltas.count { it > 16.7 }
        return "n=${sorted.size} p50=${pct(0.50).fmt()} p95=${pct(0.95).fmt()} p99=${pct(0.99).fmt()} " +
            "max=${sorted.last().fmt()} ms, >16.7ms: $slow"
    }

    private fun Double.fmt(): String = ((this * 10).toLong() / 10.0).toString()
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SettingsScreen(onBack: () -> Unit) {
    val checked = remember { mutableStateListOf(*Array(SECTIONS * ROWS_PER_SECTION) { it % 3 == 0 }) }
    var lastEvent by remember { mutableStateOf("No switch toggled yet") }
    var statsText by remember { mutableStateOf("Scroll the list or tap Auto-scroll") }
    val stats = remember { FrameStats() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var autoScrolling by remember { mutableStateOf(false) }
    // Baseline for the frame-time comparison: the same list with Compose's M3 Switch.
    var composeSwitches by remember { mutableStateOf(false) }
    val recording = listState.isScrollInProgress || autoScrolling

    LaunchedEffect(recording) {
        if (!recording) {
            statsText = stats.summary() + " · switch views built: $switchHostsCreated"
            return@LaunchedEffect
        }
        var last = -1L
        while (isActive) {
            withFrameNanos { now ->
                if (last > 0) stats.add((now - last) / 1_000_000.0)
                last = now
            }
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(
            bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + SpikeSpacing.lg,
        ),
    ) {
        item {
            Column(Modifier.padding(horizontal = SpikeSpacing.screenHorizontal)) {
                SpikeTopBar(title = "Settings", onBack = onBack)
                AppearanceControls()
                Text(lastEvent, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = SpikeSpacing.sm))
                Text(statsText, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = SpikeSpacing.xs))
                Row(horizontalArrangement = Arrangement.spacedBy(SpikeSpacing.sm), modifier = Modifier.padding(vertical = SpikeSpacing.sm)) {
                    FilledTonalButton(
                        enabled = !autoScrolling,
                        onClick = {
                            scope.launch {
                                stats.clear()
                                autoScrolling = true
                                listState.animateScrollBy(12_000f, tween(6_000, easing = LinearEasing))
                                listState.animateScrollBy(-12_000f, tween(6_000, easing = LinearEasing))
                                autoScrolling = false
                            }
                        },
                    ) { Text("Auto-scroll") }
                    FilledTonalButton(onClick = {
                        stats.clear()
                        statsText = stats.summary()
                    }) { Text("Reset stats") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(SpikeSpacing.sm)) {
                    ChoiceChip(label = "UISwitch", selected = !composeSwitches, onClick = { composeSwitches = false })
                    ChoiceChip(label = "Compose Switch", selected = composeSwitches, onClick = { composeSwitches = true })
                }
            }
        }
        for (section in 0 until SECTIONS) {
            stickyHeader(key = "header-$section") {
                Text(
                    text = "Section ${section + 1}",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = SpikeSpacing.screenHorizontal, vertical = SpikeSpacing.smd)
                        .semantics { heading() },
                )
            }
            items(count = ROWS_PER_SECTION, key = { "row-$section-$it" }, contentType = { "switch-row" }) { indexInSection ->
                val index = section * ROWS_PER_SECTION + indexInSection
                val label = "Notify for item ${index + 1}"
                GroupedRow(
                    position = ListItemPosition.from(indexInSection, ROWS_PER_SECTION),
                    modifier = Modifier.padding(horizontal = SpikeSpacing.screenHorizontal, vertical = 1.dp),
                    contentPadding = PaddingValues(start = SpikeSpacing.md, end = SpikeSpacing.sm),
                ) {
                    // The switch is the row's one accessible element and carries the label.
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f).clearAndSetSemantics { },
                    )
                    val onChange = { on: Boolean ->
                        checked[index] = on
                        lastEvent = "Row ${index + 1} -> ${if (on) "on" else "off"}"
                    }
                    if (composeSwitches) {
                        Switch(
                            checked = checked[index],
                            onCheckedChange = onChange,
                            modifier = Modifier.semantics { contentDescription = label },
                        )
                    } else {
                        NativeSwitch(checked = checked[index], onCheckedChange = onChange, accessibilityLabel = label)
                    }
                }
            }
        }
    }
}

/** Theme and layout-direction choices: the app's own settings, which the native bar follows. */
@Composable
internal fun AppearanceControls(modifier: Modifier = Modifier) {
    val settings = LocalSpikeSettings.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(SpikeSpacing.xs)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(SpikeSpacing.sm)) {
            ThemeMode.entries.forEach { mode ->
                ChoiceChip(label = mode.name, selected = settings.themeMode == mode, onClick = { settings.setThemeMode(mode) })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(SpikeSpacing.sm)) {
            ChoiceChip(label = "LTR", selected = !settings.rtl, onClick = { settings.setRtl(false) })
            ChoiceChip(label = "RTL", selected = settings.rtl, onClick = { settings.setRtl(true) })
            ChoiceChip(label = "Ask", selected = settings.askVisible, onClick = { settings.setAskVisible(!settings.askVisible) })
            ChoiceChip(label = "Save + restore UI", selected = false, onClick = settings.recreate)
        }
        if (settings.restoreCount > 0) {
            Text("Restored from saved state ${settings.restoreCount}×", style = MaterialTheme.typography.bodySmall)
        }
    }
}

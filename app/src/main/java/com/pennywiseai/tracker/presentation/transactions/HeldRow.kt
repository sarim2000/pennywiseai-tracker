package com.pennywiseai.tracker.presentation.transactions

import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * Keeps one row still on screen while the parts above it change size. Starting or ending
 * bulk-select swaps the header, drops the filters row and adds a tile, which would
 * otherwise slide another row under the finger.
 */
internal class HeldRow(private val listState: LazyListState) {
    private var list: LayoutCoordinates? = null
    private var top = 0f
    private var last: Long? = null
    internal var id by mutableStateOf<Long?>(null)

    /** Counts holds, so holding the same row again starts its time over. */
    internal var holds by mutableIntStateOf(0)

    /** Holds the row [id] where it is now, for as long as the change takes; nothing when it's off screen. */
    fun hold(id: Long) {
        val listTop = list?.takeIf { it.isAttached }?.positionInWindow()?.y ?: return
        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id } ?: return
        top = listTop + item.offset
        last = id
        this.id = id
        holds++
    }

    /** Holds the row touched last: selecting also ends from the bars, with Back or once a bulk edit is saved. */
    fun holdLast() {
        last?.let(::hold)
    }

    fun listModifier(): Modifier = Modifier.onPlaced { list = it }

    /** The list's usual `animateItem()`, off while a row is held: rows easing to their new places would pull it along. */
    fun LazyItemScope.itemAnimation(): Modifier = if (id == null) Modifier.animateItem() else Modifier

    // Positions are reported after layout and before drawing, so the correction lands in the same frame.
    fun rowModifier(id: Long): Modifier = if (this.id != id) Modifier else Modifier.onGloballyPositioned { row ->
        val moved = row.positionInWindow().y - top
        // Raw, so the header doesn't take it as the user scrolling.
        if (abs(moved) >= 1f) listState.dispatchRawDelta(moved)
    }
}

@Composable
internal fun rememberHeldRow(listState: LazyListState): HeldRow {
    val held = remember(listState) { HeldRow(listState) }
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(held.holds, dragged) {
        if (held.id == null) return@LaunchedEffect
        // The filters row's collapse is the longest part; the user's own scroll ends it at once.
        if (!dragged) delay(HOLD_MILLIS)
        held.id = null
    }
    return held
}

private const val HOLD_MILLIS = 600L

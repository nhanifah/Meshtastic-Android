/*
 * Copyright (c) 2026 Meshtastic LLC
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package org.meshtastic.feature.messaging

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.paging.compose.LazyPagingItems
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.meshtastic.core.model.Message

/** How far a jump will page back through history for a reply's original before giving up. */
private const val MAX_PAGES_TO_SEARCH = 20
private const val PAGE_WAIT_MS = 3_000L
private const val HIGHLIGHT_ALPHA = 0.35f
private const val HIGHLIGHT_HOLD_MS = 600L
private const val HIGHLIGHT_FADE_MS = 1_200

/**
 * The scroll, in pixels, that brings an item's centre to the viewport's centre. Offsets are the list's own (measured
 * from its start edge, which is the bottom in a reversed list), so the same sum works whichever way the list runs: a
 * positive scroll moves later items toward the start.
 */
internal fun centeringScrollDelta(itemOffset: Int, itemSize: Int, viewportStart: Int, viewportEnd: Int): Float {
    val itemCenter = itemOffset + itemSize / 2f
    val viewportCenter = (viewportStart + viewportEnd) / 2f
    return itemCenter - viewportCenter
}

/**
 * Tapping a reply's quote jumps to the message it quotes. The list only knows the height of rows it has drawn, so a
 * long scroll lands on an estimate and is corrected at the end; [jumping] lets the list switch row animations off
 * meanwhile, or that correction plays as rows sliding over one another. The target then lands in the middle of the
 * screen, not at the bottom edge behind the scroll button, and flashes so the eye finds it.
 */
@Stable
internal class MessageJumper(
    private val listState: LazyListState,
    private val messages: LazyPagingItems<Message>,
    private val scope: CoroutineScope,
    private val onNotFound: () -> Unit,
) {
    var jumping by mutableStateOf(false)
        private set

    /** The row being flashed, and how strongly (read while drawing, so the fade does not recompose rows). */
    var highlightedUuid by mutableStateOf<Long?>(null)
        private set

    val highlight = Animatable(0f)

    private var job: Job? = null

    fun jumpTo(packetId: Int) {
        job?.cancel()
        job = scope.launch {
            highlightedUuid = null
            highlight.snapTo(0f)
            jumping = true
            try {
                val index = findLoading(packetId)
                if (index == null) {
                    onNotFound()
                    return@launch
                }
                listState.animateScrollToItem(index)
                center(index)
                jumping = false
                flash(messages.peek(index)?.uuid)
            } finally {
                jumping = false
            }
        }
    }

    private fun indexOf(packetId: Int): Int? =
        messages.itemSnapshotList.indexOfFirst { it?.packetId == packetId }.takeIf { it != -1 }

    /** Finds the message, asking the pager for older pages (without scrolling the screen there) while it is missing. */
    private suspend fun findLoading(packetId: Int): Int? {
        var index = indexOf(packetId)
        var pages = 0
        while (index == null && pages < MAX_PAGES_TO_SEARCH && loadOlderPage()) {
            pages++
            index = indexOf(packetId)
        }
        return index
    }

    /** Fetches the page before the oldest loaded row; false when there is none, or it did not arrive in time. */
    private suspend fun loadOlderPage(): Boolean {
        val before = messages.itemCount
        if (before == 0 || messages.loadState.append.endOfPaginationReached) return false
        // Reading the oldest loaded row is what tells the pager to fetch the page beyond it.
        messages[before - 1]
        return withTimeoutOrNull(PAGE_WAIT_MS) { snapshotFlow { messages.itemCount }.first { it > before } } != null
    }

    private suspend fun center(index: Int) {
        val layout = listState.layoutInfo
        val item = layout.visibleItemsInfo.firstOrNull { it.index == index } ?: return
        val delta = centeringScrollDelta(item.offset, item.size, layout.viewportStartOffset, layout.viewportEndOffset)
        if (delta != 0f) listState.animateScrollBy(delta)
    }

    private suspend fun flash(uuid: Long?) {
        uuid ?: return
        highlightedUuid = uuid
        highlight.snapTo(HIGHLIGHT_ALPHA)
        delay(HIGHLIGHT_HOLD_MS)
        highlight.animateTo(0f, tween(HIGHLIGHT_FADE_MS))
        highlightedUuid = null
    }
}

@Composable
internal fun rememberMessageJumper(
    listState: LazyListState,
    messages: LazyPagingItems<Message>,
    scope: CoroutineScope,
    onOriginalMissing: () -> Unit,
): MessageJumper {
    val missing by rememberUpdatedState(onOriginalMissing)
    return remember(listState, messages, scope) { MessageJumper(listState, messages, scope) { missing() } }
}

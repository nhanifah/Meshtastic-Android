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
package org.meshtastic.core.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/**
 * Widths of the side panes in the resizable list-detail layout, in dp, and whether each side pane is collapsed.
 *
 * It is held above `NavDisplay`, so the layout the user set up survives navigating between nodes, tabs and screens. The
 * detail pane has no width of its own: it takes whatever the side panes leave.
 */
@Stable
class ResizablePaneState(
    listWidth: Float = DEFAULT_LIST_WIDTH,
    extraWidth: Float = DEFAULT_EXTRA_WIDTH,
    listCollapsed: Boolean = false,
    extraCollapsed: Boolean = false,
) {
    var listWidth by mutableFloatStateOf(listWidth)
        private set

    var extraWidth by mutableFloatStateOf(extraWidth)
        private set

    var listCollapsed by mutableStateOf(listCollapsed)
        private set

    var extraCollapsed by mutableStateOf(extraCollapsed)
        private set

    /** Where the pointer has dragged a divider to, before the minimum and the collapse snap are applied. */
    private var listDragRaw = 0f
    private var extraDragRaw = 0f

    /** Width at the start of the drag, which a pane dragged shut comes back to (not the minimum it passed through). */
    private var listWidthAtDragStart = 0f
    private var extraWidthAtDragStart = 0f

    fun startListDrag(shownWidth: Float) {
        listDragRaw = shownWidth
        listWidthAtDragStart = listWidth
    }

    fun startExtraDrag(shownWidth: Float) {
        extraDragRaw = shownWidth
        extraWidthAtDragStart = extraWidth
    }

    /** Moves the list divider by [delta] dp; a positive delta widens the list. */
    fun dragList(delta: Float, minWidth: Float, maxWidth: Float) {
        listDragRaw += delta
        resolveDrag(listDragRaw, minWidth, maxWidth).let { (collapsed, width) ->
            listCollapsed = collapsed
            listWidth = if (collapsed) listWidthAtDragStart else width
        }
    }

    /** Moves the extra-pane divider by [delta] dp; a positive delta (pointer moving left) widens the extra pane. */
    fun dragExtra(delta: Float, minWidth: Float, maxWidth: Float) {
        extraDragRaw += delta
        resolveDrag(extraDragRaw, minWidth, maxWidth).let { (collapsed, width) ->
            extraCollapsed = collapsed
            extraWidth = if (collapsed) extraWidthAtDragStart else width
        }
    }

    fun toggleList() {
        listCollapsed = !listCollapsed
    }

    fun toggleExtra() {
        extraCollapsed = !extraCollapsed
    }

    fun showList() {
        listCollapsed = false
    }

    fun showExtra() {
        extraCollapsed = false
    }

    companion object {
        const val DEFAULT_LIST_WIDTH = 360f
        const val DEFAULT_EXTRA_WIDTH = 420f

        /** Dragging a pane below this fraction of its minimum width collapses it; above it, it stops at the minimum. */
        const val COLLAPSE_FRACTION = 0.6f

        /**
         * Resolves a raw drag position into (collapsed, width). Below [COLLAPSE_FRACTION] of [minWidth] the pane
         * collapses; otherwise it is clamped to [minWidth]..[maxWidth]. Pure, so the snap rule can be unit tested.
         */
        fun resolveDrag(raw: Float, minWidth: Float, maxWidth: Float): Pair<Boolean, Float> =
            if (raw < minWidth * COLLAPSE_FRACTION) {
                true to minWidth
            } else {
                false to raw.coerceIn(minWidth, maxOf(minWidth, maxWidth))
            }

        val Saver =
            listSaver<ResizablePaneState, Any>(
                save = { listOf(it.listWidth, it.extraWidth, it.listCollapsed, it.extraCollapsed) },
                restore = {
                    ResizablePaneState(
                        listWidth = it[0] as Float,
                        extraWidth = it[1] as Float,
                        listCollapsed = it[2] as Boolean,
                        extraCollapsed = it[3] as Boolean,
                    )
                },
            )
    }
}

@Composable
fun rememberResizablePaneState(): ResizablePaneState =
    rememberSaveable(saver = ResizablePaneState.Saver) { ResizablePaneState() }

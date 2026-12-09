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

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalDragHandle
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.resize_panel
import org.meshtastic.core.resources.show_panel
import org.meshtastic.core.ui.icon.KeyboardArrowLeft
import org.meshtastic.core.ui.icon.KeyboardArrowRight
import org.meshtastic.core.ui.icon.MeshtasticIcons
import kotlin.reflect.KClass

/** Pane role of an entry, read from the metadata that `ListDetailSceneStrategy.listPane()` and friends attach. */
internal enum class PaneRole {
    List,
    Detail,
    Extra,
}

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
private object PaneRoles {
    // The metadata key and value classes are read off the public builders rather than named directly, so this keeps
    // working if the library renames its internal key or metadata classes.
    private val listMetadata = ListDetailSceneStrategy.listPane()
    val key: String = listMetadata.keys.single()
    private val classes: Map<KClass<*>, PaneRole> =
        mapOf(
            listMetadata.getValue(key)::class to PaneRole.List,
            ListDetailSceneStrategy.detailPane().getValue(key)::class to PaneRole.Detail,
            ListDetailSceneStrategy.extraPane().getValue(key)::class to PaneRole.Extra,
        )

    fun of(metadata: Map<String, Any>): PaneRole? = metadata[key]?.let { classes[it::class] }
}

internal fun <T : Any> NavEntry<T>.paneRole(): PaneRole? = PaneRoles.of(metadata)

/** The list, detail and extra entries a resizable scene shows, picked from the end of the back stack. */
internal data class ResizablePanes<T : Any>(val list: NavEntry<T>, val detail: NavEntry<T>?, val extra: NavEntry<T>?)

/**
 * Picks the panes from the trailing run of pane entries. The top entry decides the shape: a list shows alone, a detail
 * shows beside the list before it, an extra beside the detail and list before it. Returns null when the top entry is
 * not a pane, or its list (or, for an extra, its detail) is missing.
 */
internal fun <T : Any> selectResizablePanes(
    entries: List<NavEntry<T>>,
    roleOf: (NavEntry<T>) -> PaneRole?,
): ResizablePanes<T>? {
    var start = entries.size
    while (start > 0 && roleOf(entries[start - 1]) != null) start--
    val run = entries.subList(start, entries.size)
    val top = run.lastOrNull() ?: return null

    fun lastBefore(index: Int, role: PaneRole): Int = (index - 1 downTo 0).firstOrNull { roleOf(run[it]) == role } ?: -1

    return when (roleOf(top)) {
        PaneRole.List -> ResizablePanes(list = top, detail = null, extra = null)

        PaneRole.Detail -> {
            val list = lastBefore(run.lastIndex, PaneRole.List)
            if (list < 0) null else ResizablePanes(list = run[list], detail = top, extra = null)
        }

        PaneRole.Extra -> {
            val detail = lastBefore(run.lastIndex, PaneRole.Detail)
            val list = if (detail < 0) -1 else lastBefore(detail, PaneRole.List)
            if (list < 0) null else ResizablePanes(list = run[list], detail = run[detail], extra = top)
        }

        null -> null
    }
}

/**
 * Lays out list-detail entries side by side with draggable dividers, on windows wide enough for two panes.
 *
 * Material's list-detail scene supports dragging only while exactly two panes are shown, and never collapses a pane.
 * This strategy lets every divider be dragged, and a side pane dragged past its minimum width collapses into a slim
 * rail with a button that brings it back (double-clicking a divider does the same). When [enabled] is false, or the
 * back stack top is not a list-detail pane, it returns null so the next strategy handles the entries.
 */
class ResizablePaneSceneStrategy<T : Any>(private val enabled: Boolean, private val state: ResizablePaneState) :
    SceneStrategy<T> {
    override fun SceneStrategyScope<T>.calculateScene(entries: List<NavEntry<T>>): Scene<T>? {
        val panes = if (enabled) selectResizablePanes(entries) { it.paneRole() } else null
        return panes?.let {
            ResizablePaneScene(
                key = ResizablePaneSceneKey(it.list.contentKey),
                entries = listOfNotNull(it.list, it.detail, it.extra),
                previousEntries = entries.dropLast(1),
                panes = it,
                state = state,
            )
        }
    }
}

/** Keyed on the list entry only, so opening another detail or extra updates the scene in place, without a crossfade. */
private data class ResizablePaneSceneKey(val listContentKey: Any)

private class ResizablePaneScene<T : Any>(
    override val key: Any,
    override val entries: List<NavEntry<T>>,
    override val previousEntries: List<NavEntry<T>>,
    private val panes: ResizablePanes<T>,
    private val state: ResizablePaneState,
) : Scene<T> {
    override val content: @Composable () -> Unit = { ResizablePaneLayout(panes, state) }
}

private val ListMinWidth = 280.dp
private val DetailMinWidth = 360.dp
private val ExtraMinWidth = 320.dp
private val DividerWidth = 16.dp
private val CollapsedRailWidth = 40.dp

@Suppress("LongMethod", "CyclomaticComplexMethod")
@Composable
private fun <T : Any> ResizablePaneLayout(panes: ResizablePanes<T>, state: ResizablePaneState) {
    val hasDetail = panes.detail != null
    val hasExtra = panes.extra != null

    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLow)) {
        val available = maxWidth
        // With no detail yet the list cannot hide: the window would be empty.
        val listOpenWanted = !state.listCollapsed || !hasDetail
        val extraOpen = hasExtra && !state.extraCollapsed

        fun dividers(listOpen: Boolean): Dp = (if (listOpen) DividerWidth else CollapsedRailWidth) +
            if (hasExtra) (if (extraOpen) DividerWidth else CollapsedRailWidth) else 0.dp

        // On a window too narrow for all three minimums, the list steps aside (without forgetting the user's choice)
        // so the pane that was just opened stays usable.
        val fitsAll =
            ListMinWidth + DetailMinWidth + (if (extraOpen) ExtraMinWidth else 0.dp) + dividers(listOpen = true) <=
                available
        val listOpen = listOpenWanted && (fitsAll || !extraOpen)
        val spare = available - dividers(listOpen) - DetailMinWidth

        val extraWidth =
            if (extraOpen) {
                state.extraWidth.dp.coerceIn(
                    ExtraMinWidth,
                    maxOf(ExtraMinWidth, spare - if (listOpen) ListMinWidth else 0.dp),
                )
            } else {
                0.dp
            }
        val listWidth =
            if (listOpen) state.listWidth.dp.coerceIn(ListMinWidth, maxOf(ListMinWidth, spare - extraWidth)) else 0.dp
        val listMax = spare - extraWidth
        val extraMax = spare - listWidth

        var draggingList by remember { mutableStateOf(false) }
        var draggingExtra by remember { mutableStateOf(false) }
        val shownList = animatedPaneWidth(listWidth, draggingList)
        val shownExtra = animatedPaneWidth(extraWidth, draggingExtra)

        Row(Modifier.fillMaxSize()) {
            SidePane(
                width = shownList,
                contentWidth = if (listOpen) listWidth else maxOf(state.listWidth.dp, ListMinWidth),
                alignEnd = false,
            ) {
                panes.list.Content()
            }

            PaneDivider(
                collapsed = !listOpen,
                restoreIcon = MeshtasticIcons.KeyboardArrowRight,
                canCollapse = hasDetail,
                onDragStart = {
                    draggingList = true
                    state.startListDrag(listWidth.value)
                },
                onDrag = { delta -> state.dragList(delta, ListMinWidth.value, listMax.value) },
                onDragStop = { draggingList = false },
                onToggle = { if (hasDetail) state.toggleList() },
                onRestore = state::showList,
            )

            Box(Modifier.weight(1f).fillMaxHeight().clipToBounds()) { panes.detail?.Content() }

            panes.extra?.let { extra ->
                PaneDivider(
                    collapsed = !extraOpen,
                    restoreIcon = MeshtasticIcons.KeyboardArrowLeft,
                    canCollapse = true,
                    onDragStart = {
                        draggingExtra = true
                        state.startExtraDrag(extraWidth.value)
                    },
                    // Dragging the divider left widens the extra pane.
                    onDrag = { delta -> state.dragExtra(-delta, ExtraMinWidth.value, extraMax.value) },
                    onDragStop = { draggingExtra = false },
                    onToggle = state::toggleExtra,
                    onRestore = state::showExtra,
                )
                SidePane(
                    width = shownExtra,
                    contentWidth = if (extraOpen) extraWidth else maxOf(state.extraWidth.dp, ExtraMinWidth),
                    alignEnd = true,
                ) {
                    extra.Content()
                }
            }
        }
    }
}

/**
 * Follows [target] exactly while the user drags (no lag behind the pointer), and animates otherwise: a pane collapsing,
 * coming back, or a side pane appearing when an extra entry opens.
 */
@Composable
private fun animatedPaneWidth(target: Dp, dragging: Boolean): Dp {
    val width = remember { Animatable(target, Dp.VectorConverter) }
    LaunchedEffect(target, dragging) {
        val crossingZero = (target == 0.dp) != (width.targetValue == 0.dp)
        if (dragging && !crossingZero && width.value > 0.dp) {
            width.snapTo(target)
        } else {
            width.animateTo(
                target,
                spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy),
            )
        }
    }
    return width.value
}

/**
 * A side pane that slides rather than squashes: its content keeps [contentWidth] and is clipped to the animated
 * [width], so text does not reflow on every frame of a collapse.
 */
@Composable
private fun SidePane(width: Dp, contentWidth: Dp, alignEnd: Boolean, content: @Composable () -> Unit) {
    if (width <= 0.dp) return
    Box(Modifier.width(width).fillMaxHeight().clipToBounds()) {
        Box(
            Modifier.fillMaxHeight()
                .wrapContentWidth(if (alignEnd) Alignment.Start else Alignment.End, unbounded = true)
                .width(contentWidth),
        ) {
            content()
        }
    }
}

@Composable
private fun PaneDivider(
    collapsed: Boolean,
    restoreIcon: ImageVector,
    canCollapse: Boolean,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragStop: () -> Unit,
    onToggle: () -> Unit,
    onRestore: () -> Unit,
) {
    val density = LocalDensity.current
    val interactionSource = remember { MutableInteractionSource() }
    // The drag start is taken on the first delta, synchronously: draggable's onDragStarted runs in a coroutine that can
    // land after the first deltas and would reset the drag origin underneath them.
    var dragging by remember { mutableStateOf(false) }
    val dragState = rememberDraggableState { px ->
        if (!dragging) {
            dragging = true
            onDragStart()
        }
        onDrag(with(density) { px.toDp().value })
    }
    val description = stringResource(Res.string.resize_panel)

    Box(
        Modifier.width(if (collapsed) CollapsedRailWidth else DividerWidth)
            .fillMaxHeight()
            .pointerHoverIcon(HorizontalResizePointerIcon)
            // Outside the draggable, so the drag sees the press first.
            .pointerInput(canCollapse) { detectTapGestures(onDoubleTap = { if (canCollapse) onToggle() }) }
            .draggable(
                state = dragState,
                orientation = Orientation.Horizontal,
                interactionSource = interactionSource,
                onDragStopped = {
                    if (dragging) onDragStop()
                    dragging = false
                },
            )
            .semantics {
                contentDescription = description
                if (canCollapse) {
                    onClick {
                        onToggle()
                        true
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        VerticalDragHandle(interactionSource = interactionSource)
        if (collapsed) {
            FilledTonalIconButton(
                onClick = onRestore,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp).size(32.dp),
            ) {
                Icon(restoreIcon, contentDescription = stringResource(Res.string.show_panel))
            }
        }
    }
}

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

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import org.meshtastic.core.common.util.isSameLocalDay
import org.meshtastic.core.model.ContactKey
import org.meshtastic.core.model.Message
import org.meshtastic.core.model.Node
import org.meshtastic.core.model.NodeAddress
import org.meshtastic.core.model.Reaction
import org.meshtastic.core.model.hasDisplayName
import org.meshtastic.core.ui.component.ListScrollbar
import org.meshtastic.feature.messaging.component.DateSeparator
import org.meshtastic.feature.messaging.component.MessageItem
import org.meshtastic.feature.messaging.component.MessageStatusDialog
import org.meshtastic.feature.messaging.component.ReactionDialog
import org.meshtastic.feature.messaging.component.UnreadMessagesDivider
import kotlin.math.abs

private const val HEX_RADIX = 16

/**
 * Messages merge into one visual group only when they are from the same sender AND close in time. The group header
 * carries the run's only timestamp, so a run must never span messages minutes apart from what the header shows.
 */
internal const val GROUPING_WINDOW_MILLIS = 10 * 60 * 1000L

// Gap measured on displayTime (mesh time), not receivedTime: a backlog sync after being offline delivers hours of
// conversation with near-identical receipt times, which would otherwise collapse into one block under a single header.
internal fun isSameGroup(older: Message, newer: Message): Boolean = older.fromLocal == newer.fromLocal &&
    (newer.fromLocal || older.node.num == newer.node.num) &&
    abs(newer.displayTime - older.displayTime) <= GROUPING_WINDOW_MILLIS

internal data class MessageListHandlers(
    val onUnreadChanged: (Long, Long) -> Unit,
    val onSendReaction: (String, Int) -> Unit,
    val onClickChip: (Node) -> Unit,
    val onDeleteMessages: (List<Long>) -> Unit,
    /** Replaces a failed message with a fresh send of its text; the action decides whether sending is allowed. */
    val onResendMessage: (Message) -> Unit,
    val onReply: (Message?) -> Unit,
    val onTranslate: (Message) -> Unit = {},
    val onToggleTranslation: (Message) -> Unit = {},
    /** Opens the traceroute log for a node number, from a direct message's delivery dialog. */
    val onTraceroute: (Int) -> Unit = {},
    /** A reply's original is not in this conversation's history (deleted, or older than the search reaches). */
    val onOriginalNotFound: () -> Unit = {},
    /**
     * Every node with its live last-heard and hop count, read when a delivery dialog names a relay.
     * [MessageListPagedState.nodeMap] keeps stale telemetry on purpose, and relay resolution picks among candidates by
     * exactly those fields.
     */
    val liveNodes: () -> List<Node> = { emptyList() },
)

internal data class MessageListPagedState(
    /** Nodes by number as the rows draw them; see [MessageViewModel.messageNodes] for why it rarely changes. */
    val nodeMap: Map<Int, Node>,
    val ourNode: Node?,
    val messages: LazyPagingItems<Message>,
    val selectedIds: MutableState<Set<Long>>,
    val contactKey: String,
    val firstUnreadMessageUuid: Long? = null,
    val hasUnreadMessages: Boolean = false,
    val filteredCount: Int = 0,
    val showFiltered: Boolean = false,
    val filteringDisabled: Boolean = false,
    val searchQuery: String = "",
    val translationAvailable: Boolean = false,
    val showFullMessageTimestamps: Boolean = false,
    /** False for an archived conversation: existing reactions still render, but none can be added. */
    val canReact: Boolean = true,
    /** False for an archived conversation: its channel is gone, so nothing can be sent or resent into it. */
    val canSend: Boolean = true,
)

@Composable
private fun DeliveryStatusDialog(
    message: Message,
    lookups: DeliveryLookups,
    isDirectMessage: Boolean,
    canSend: Boolean,
    handlers: MessageListHandlers,
    onDismiss: () -> Unit,
) {
    val tracerouteTarget = lookups.recipientNum?.takeIf { isDirectMessage && message.fromLocal }
    MessageStatusDialog(
        message = message,
        isDirectMessage = isDirectMessage,
        resolveRelay = lookups.resolveRelay,
        recipientName = lookups.recipientName,
        onTraceroute =
        tracerouteTarget?.let { num ->
            {
                onDismiss()
                handlers.onTraceroute(num)
            }
        },
        resendOption = message.isStatusRetryable(isDirectMessage) && canSend,
        onResend = {
            handlers.onResendMessage(message)
            onDismiss()
        },
        onDismiss = onDismiss,
    )
}

private fun MutableState<Set<Long>>.toggle(uuid: Long) {
    value =
        if (value.contains(uuid)) {
            value - uuid
        } else {
            value + uuid
        }
}

@Composable
internal fun MessageListPaged(
    state: MessageListPagedState,
    handlers: MessageListHandlers,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    quickEmojis: List<String> = emptyList(),
) {
    val haptics = LocalHapticFeedback.current
    val inSelectionMode by remember { derivedStateOf { state.selectedIds.value.isNotEmpty() } }

    val nodeMap = state.nodeMap
    val isDirectMessageConversation =
        remember(state.contactKey) { ContactKey(state.contactKey).addressString != NodeAddress.ID_BROADCAST }

    val lookups = rememberDeliveryLookups(state, nodeMap, handlers.liveNodes)

    var showStatusDialog by remember { mutableStateOf<Message?>(null) }
    showStatusDialog?.let { message ->
        DeliveryStatusDialog(
            message = message,
            lookups = lookups,
            isDirectMessage = isDirectMessageConversation,
            canSend = state.canSend,
            handlers = handlers,
            onDismiss = { showStatusDialog = null },
        )
    }

    val reactorNames =
        remember(nodeMap) { nodeMap.values.filter { it.hasDisplayName }.associate { it.user.id to it.displayName } }

    var showReactionDialog by remember { mutableStateOf<List<Reaction>?>(null) }
    showReactionDialog?.let { reactions ->
        ReactionDialog(
            reactions = reactions,
            myId = state.ourNode?.user?.id,
            reactorNames = reactorNames,
            canReact = state.canReact,
            resolveRelay = lookups.resolveRelay,
            nodeName = lookups.nodeName,
            onDismiss = { showReactionDialog = null },
            onResend = { reaction ->
                handlers.onSendReaction(reaction.emoji, reaction.replyId)
                showReactionDialog = null
            },
        )
    }

    val coroutineScope = rememberCoroutineScope()

    // Disable auto-scroll when any dialog is open to prevent list jumping
    val hasDialogOpen = showStatusDialog != null || showReactionDialog != null

    // Track unread count based on scroll position
    UpdateUnreadCountPaged(listState = listState, messages = state.messages, onUnreadChange = handlers.onUnreadChanged)

    // Auto-scroll to bottom when new messages arrive
    AutoScrollToBottomPaged(
        listState = listState,
        messages = state.messages,
        hasUnreadMessages = state.hasUnreadMessages,
        hasDialogOpen = hasDialogOpen,
    )

    MessageListPagedContent(
        listState = listState,
        state = state,
        handlers = handlers,
        inSelectionMode = inSelectionMode,
        coroutineScope = coroutineScope,
        haptics = haptics,
        isDirectMessageConversation = isDirectMessageConversation,
        onShowStatusDialog = { showStatusDialog = it },
        onShowReactions = { showReactionDialog = it },
        modifier = modifier,
        quickEmojis = quickEmojis,
    )
}

/**
 * What a row draws that is the same for every row of the conversation. Only scalars, compared by value, so a change to
 * list state no row draws (the filtered count, the unread marker) leaves every row skippable.
 */
private data class MessageRowOptions(
    val contactKey: String,
    val showFullMessageTimestamp: Boolean,
    val canReact: Boolean,
    val canReply: Boolean,
    val searchQuery: String,
    val translationAvailable: Boolean,
    val isDirectMessage: Boolean,
)

/**
 * Everything a row can do, created once per list. Each action reads the list's current state when it runs, so rows hold
 * one unchanging instance instead of a fresh lambda per recomposition capturing whatever was current then.
 */
// One field per MessageItem callback; splitting it would only hand rows several objects instead of one.
@Suppress("LongParameterList")
private class MessageRowActions(
    val toggleSelected: (Long) -> Unit,
    val onBubbleClick: (Long) -> Unit,
    val onBubbleLongClick: (Long) -> Unit,
    val setOpenReactionBar: (Long?) -> Unit,
    val onDelete: (Long) -> Unit,
    val onClickChip: (Node) -> Unit,
    val onStatus: (Message) -> Unit,
    val onReply: (Message) -> Unit,
    val sendReaction: (Message, String) -> Unit,
    val onShowReactions: (Message) -> Unit,
    val navigateToOriginal: (Message) -> Unit,
    val onTranslate: (Message) -> Unit,
    val onToggleTranslation: (Message) -> Unit,
)

@Suppress("LongParameterList", "LongMethod")
@Composable
private fun rememberMessageRowActions(
    state: MessageListPagedState,
    handlers: MessageListHandlers,
    inSelectionMode: Boolean,
    openReactionBarFor: Long?,
    onOpenReactionBarChange: (Long?) -> Unit,
    haptics: HapticFeedback,
    onShowStatusDialog: (Message) -> Unit,
    onShowReactions: (List<Reaction>) -> Unit,
    jumper: MessageJumper,
): MessageRowActions {
    val currentState by rememberUpdatedState(state)
    val currentHandlers by rememberUpdatedState(handlers)
    val currentInSelectionMode by rememberUpdatedState(inSelectionMode)
    val currentOpenReactionBarFor by rememberUpdatedState(openReactionBarFor)
    val currentOnOpenReactionBarChange by rememberUpdatedState(onOpenReactionBarChange)
    val currentOnShowStatusDialog by rememberUpdatedState(onShowStatusDialog)
    val currentOnShowReactions by rememberUpdatedState(onShowReactions)
    return remember(haptics, jumper) {
        MessageRowActions(
            toggleSelected = { uuid -> currentState.selectedIds.toggle(uuid) },
            // A tap that closes another row's bar is spent doing just that, the same way the owning row swallows it.
            onBubbleClick = { uuid ->
                when {
                    currentOpenReactionBarFor != null -> currentOnOpenReactionBarChange(null)
                    currentInSelectionMode -> currentState.selectedIds.toggle(uuid)
                }
            },
            onBubbleLongClick = { uuid ->
                if (currentInSelectionMode) currentState.selectedIds.toggle(uuid)
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            },
            setOpenReactionBar = { uuid -> currentOnOpenReactionBarChange(uuid) },
            onDelete = { uuid -> currentHandlers.onDeleteMessages(listOf(uuid)) },
            onClickChip = { node -> currentHandlers.onClickChip(node) },
            onStatus = { message -> currentOnShowStatusDialog(message) },
            onReply = { message -> currentHandlers.onReply(message) },
            sendReaction = { message, emoji ->
                val myId = currentState.ourNode?.user?.id
                val hasReacted =
                    message.emojis.any { reaction ->
                        (reaction.user.id == myId || reaction.user.id == NodeAddress.ID_LOCAL) &&
                            reaction.emoji == emoji
                    }
                if (!hasReacted) currentHandlers.onSendReaction(emoji, message.packetId)
            },
            onShowReactions = { message -> currentOnShowReactions(message.emojis) },
            navigateToOriginal = { message -> message.replyId?.takeIf { it != 0 }?.let(jumper::jumpTo) },
            onTranslate = { message -> currentHandlers.onTranslate(message) },
            onToggleTranslation = { message -> currentHandlers.onToggleTranslation(message) },
        )
    }
}

@Suppress("LongMethod", "CyclomaticComplexMethod")
@Composable
private fun MessageListPagedContent(
    listState: LazyListState,
    state: MessageListPagedState,
    handlers: MessageListHandlers,
    inSelectionMode: Boolean,
    coroutineScope: CoroutineScope,
    haptics: HapticFeedback,
    isDirectMessageConversation: Boolean,
    onShowStatusDialog: (Message) -> Unit,
    onShowReactions: (List<Reaction>) -> Unit,
    modifier: Modifier = Modifier,
    quickEmojis: List<String>,
) {
    // Calculate unread divider position using snapshot to avoid side-effects and improve performance
    // Optimized: Use full snapshot index to correctly match LazyColumn index range
    val unreadDividerIndex by
        remember(state.messages.itemCount, state.firstUnreadMessageUuid) {
            derivedStateOf {
                val uuid = state.firstUnreadMessageUuid ?: return@derivedStateOf null
                state.messages.itemSnapshotList.indexOfFirst { it?.uuid == uuid }.takeIf { it != -1 }
            }
        }

    val jumper = rememberMessageJumper(listState, state.messages, coroutineScope, handlers.onOriginalNotFound)

    // Disable animations during scroll to prevent jank/stutter, and for the whole of a jump to a quoted message: its
    // end-of-scroll correction would otherwise play as rows sliding over one another.
    val enableAnimations by remember { derivedStateOf { !listState.isScrollInProgress && !jumper.jumping } }

    // One bar at a time, owned above the rows: a row cannot see a tap that lands on another row or on the space
    // between them, and two rows owning their own state could both be open at once.
    var openReactionBarFor by remember { mutableStateOf<Long?>(null) }

    // Back closes it too: it is transient UI, and leaving it open would make Back look unresponsive.
    val reactionBarBackState = rememberNavigationEventState(NavigationEventInfo.None)
    NavigationBackHandler(
        state = reactionBarBackState,
        isBackEnabled = openReactionBarFor != null,
        onBackCompleted = { openReactionBarFor = null },
    )

    val actions =
        rememberMessageRowActions(
            state = state,
            handlers = handlers,
            inSelectionMode = inSelectionMode,
            openReactionBarFor = openReactionBarFor,
            onOpenReactionBarChange = { openReactionBarFor = it },
            haptics = haptics,
            onShowStatusDialog = onShowStatusDialog,
            onShowReactions = onShowReactions,
            jumper = jumper,
        )
    val rowOptions =
        MessageRowOptions(
            contactKey = state.contactKey,
            showFullMessageTimestamp = state.showFullMessageTimestamps,
            canReact = state.canReact,
            canReply = state.canSend,
            searchQuery = state.searchQuery,
            translationAvailable = state.translationAvailable,
            isDirectMessage = isDirectMessageConversation,
        )
    val selectedIds = state.selectedIds
    val ourNode = state.ourNode

    Box(
        modifier =
        modifier.fillMaxSize().pointerInput(Unit) {
            // Only taps no row consumed reach here, so this closes on the background without stealing a tap meant
            // for a bubble or an emoji.
            detectTapGestures { openReactionBarFor = null }
        },
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            reverseLayout = true,
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            items(
                count = state.messages.itemCount,
                key = state.messages.itemKey { it.uuid },
                contentType = state.messages.itemContentType { "message" },
            ) { index ->
                val message = state.messages[index]
                val visuallyPrevMessage = if (index < state.messages.itemCount - 1) state.messages[index + 1] else null
                val visuallyNextMessage = if (index > 0) state.messages[index - 1] else null

                val hasSamePrev =
                    message != null && visuallyPrevMessage != null && isSameGroup(visuallyPrevMessage, message)

                val hasSameNext =
                    message != null && visuallyNextMessage != null && isSameGroup(message, visuallyNextMessage)

                if (message != null && ourNode != null) {
                    // Keyed on the row alone, so one row's selection changing recomposes that row and no other.
                    val selected by
                        remember(message.uuid) { derivedStateOf { selectedIds.value.contains(message.uuid) } }
                    val isFirstUnread = state.hasUnreadMessages && unreadDividerIndex == index
                    val itemModifier = if (enableAnimations) Modifier.animateItem() else Modifier
                    // The separator belongs above the first message of each local day. At the top of the loaded
                    // range there is no older message to compare against, so only label it once paging has
                    // confirmed there is nothing older — otherwise the label would move as pages arrive.
                    val startsNewDay =
                        if (visuallyPrevMessage != null) {
                            !isSameLocalDay(visuallyPrevMessage.displayTime, message.displayTime)
                        } else {
                            state.messages.loadState.append.endOfPaginationReached
                        }

                    if (isFirstUnread || startsNewDay) {
                        // Wrap in Column to prevent overlapping of divider and message item
                        // Apply animation to the container Column once
                        Column(modifier = itemModifier) {
                            if (startsNewDay) DateSeparator(timestampMillis = message.displayTime)
                            if (isFirstUnread) UnreadMessagesDivider()
                            RenderPagedChatMessageRow(
                                message = message,
                                ourNode = ourNode,
                                nodeMap = state.nodeMap,
                                isSelected = selected,
                                inSelectionMode = inSelectionMode,
                                quickReactionsOpen = openReactionBarFor == message.uuid,
                                jumper = jumper,
                                showUserName = !hasSamePrev,
                                hasSamePrev = hasSamePrev,
                                hasSameNext = hasSameNext,
                                options = rowOptions,
                                quickEmojis = quickEmojis,
                                actions = actions,
                            )
                        }
                    } else {
                        RenderPagedChatMessageRow(
                            message = message,
                            ourNode = ourNode,
                            nodeMap = state.nodeMap,
                            isSelected = selected,
                            inSelectionMode = inSelectionMode,
                            quickReactionsOpen = openReactionBarFor == message.uuid,
                            jumper = jumper,
                            showUserName = !hasSamePrev,
                            hasSamePrev = hasSamePrev,
                            hasSameNext = hasSameNext,
                            options = rowOptions,
                            quickEmojis = quickEmojis,
                            actions = actions,
                            modifier = itemModifier,
                        )
                    }
                }
            }

            // Loading indicator at the end (top when reversed) when loading more items
            state.messages.apply {
                when {
                    loadState.append is LoadState.Loading -> {
                        item(key = "append_loading", contentType = "loading") {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator()
                            }
                        }
                    }
                }
            }
        }
        ListScrollbar(listState)
    }
}

@Suppress("LongParameterList")
@Composable
private fun RenderPagedChatMessageRow(
    message: Message,
    ourNode: Node,
    nodeMap: Map<Int, Node>,
    isSelected: Boolean,
    inSelectionMode: Boolean,
    quickReactionsOpen: Boolean,
    jumper: MessageJumper,
    showUserName: Boolean,
    hasSamePrev: Boolean,
    hasSameNext: Boolean,
    options: MessageRowOptions,
    quickEmojis: List<String>,
    actions: MessageRowActions,
    modifier: Modifier = Modifier,
) {
    val node = nodeMap[message.node.num] ?: message.node

    // Resolve an @mention token ("!<hex>" = numeric node id) back to its node for live name + tap-to-open.
    val resolveMention: (String) -> Node? =
        remember(nodeMap) { { id -> id.removePrefix("!").toLongOrNull(HEX_RADIX)?.toInt()?.let { nodeMap[it] } } }

    MessageItem(
        contactKey = options.contactKey,
        modifier = modifier,
        node = node,
        ourNode = ourNode,
        message = message,
        selected = isSelected,
        inSelectionMode = inSelectionMode,
        quickReactionsOpen = quickReactionsOpen,
        onQuickReactionsOpenChange = { open -> actions.setOpenReactionBar(if (open) message.uuid else null) },
        onClick = { actions.onBubbleClick(message.uuid) },
        onLongClick = { actions.onBubbleLongClick(message.uuid) },
        onSelect = { actions.toggleSelected(message.uuid) },
        onDelete = { actions.onDelete(message.uuid) },
        onClickChip = actions.onClickChip,
        resolveMention = resolveMention,
        onStatusClick = { actions.onStatus(message) },
        onReply = { actions.onReply(message) },
        emojis = message.emojis,
        showUserName = showUserName,
        showFullMessageTimestamp = options.showFullMessageTimestamp,
        sendReaction = { emoji -> actions.sendReaction(message, emoji) },
        onShowReactions = { actions.onShowReactions(message) },
        onNavigateToOriginalMessage = { actions.navigateToOriginal(message) },
        highlightAlpha = { if (jumper.highlightedUuid == message.uuid) jumper.highlight.value else 0f },
        hasSamePrev = hasSamePrev,
        hasSameNext = hasSameNext,
        quickEmojis = quickEmojis,
        canReact = options.canReact,
        canReply = options.canReply,
        searchQuery = options.searchQuery,
        translationAvailable = options.translationAvailable,
        isDirectMessage = options.isDirectMessage,
        onTranslate = { actions.onTranslate(message) },
        onToggleTranslation = { actions.onToggleTranslation(message) },
    )
}

@Suppress("CyclomaticComplexMethod")
@Composable
private fun AutoScrollToBottomPaged(
    listState: LazyListState,
    messages: LazyPagingItems<Message>,
    hasUnreadMessages: Boolean,
    hasDialogOpen: Boolean = false,
    itemThreshold: Int = 3,
) = with(listState) {
    // Cache whether we were at the bottom - only update when not actively scrolling
    // This prevents stuttering while still tracking position for auto-scroll
    var cachedAtBottom by remember { mutableStateOf(true) }

    val isCurrentlyAtBottom by
        remember(hasUnreadMessages, hasDialogOpen) {
            derivedStateOf {
                if (hasDialogOpen) {
                    false
                } else {
                    val isAtBottom =
                        firstVisibleItemIndex == 0 &&
                            firstVisibleItemScrollOffset <= UnreadUiDefaults.AUTO_SCROLL_BOTTOM_OFFSET_TOLERANCE
                    val isNearBottom = firstVisibleItemIndex <= itemThreshold
                    isAtBottom || (!hasUnreadMessages && isNearBottom)
                }
            }
        }

    // Update cached position only when scroll is idle to prevent stuttering
    LaunchedEffect(isScrollInProgress) {
        if (!isScrollInProgress) {
            cachedAtBottom = isCurrentlyAtBottom
        }
    }

    // Consolidated scroll logic to prevent race conditions
    // Fixes issue where multiple scroll operations could trigger simultaneously
    // by unifying all scroll triggers into a single LaunchedEffect
    LaunchedEffect(messages.itemCount) {
        // Use cached position (captured when scroll was idle) to decide if we should auto-scroll
        // This prevents race conditions where new message renders before we check position
        if (cachedAtBottom && messages.itemCount > 0) {
            scrollToItem(0)
            // Update cache immediately after scrolling
            cachedAtBottom = true
        }
    }
}

private fun findFirstVisibleUnreadMessage(messages: LazyPagingItems<Message>, visibleIndex: Int): Message? {
    val snapshot = messages.itemSnapshotList
    if (visibleIndex >= snapshot.size) return null
    val firstVisibleUnreadIndex =
        (visibleIndex until snapshot.size).firstOrNull { i ->
            val msg = snapshot[i]
            msg != null && !msg.read && !msg.fromLocal
        }
    return firstVisibleUnreadIndex?.let { snapshot[it] }
}

private fun findLastUnreadMessageIndex(messages: LazyPagingItems<Message>): Int? {
    val snapshot = messages.itemSnapshotList
    return (0 until snapshot.size).lastOrNull { i ->
        val msg = snapshot[i]
        msg != null && !msg.read && !msg.fromLocal
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun UpdateUnreadCountPaged(
    listState: LazyListState,
    messages: LazyPagingItems<Message>,
    onUnreadChange: (Long, Long) -> Unit,
) {
    val currentOnUnreadChange by rememberUpdatedState(onUnreadChange)
    var isResumed by remember { mutableStateOf(false) }

    // Track lifecycle state changes
    LifecycleResumeEffect(Unit) {
        isResumed = true
        onPauseOrDispose { isResumed = false }
    }

    // Track remote message count to restart effect when remote messages change
    // This fixes race condition when sending/receiving messages during debounce period
    // Optimized: Use itemSnapshotList instead of iterating through indices
    val remoteMessageCount by
        remember(messages.itemCount) { derivedStateOf { messages.itemSnapshotList.items.count { !it.fromLocal } } }

    // Mark messages as read after debounce period
    // Handles both scrolling cases and when all unread messages are visible without scrolling
    // Effect restarts when isResumed changes, so returning from background will restart the debounce
    LaunchedEffect(remoteMessageCount, listState, isResumed) {
        snapshotFlow {
            // Emit when scroll stops OR when at initial position (covers no-scroll case)
            // Include isResumed in the snapshot so lifecycle changes trigger new emissions
            if (listState.isScrollInProgress || !isResumed) {
                null // Scrolling in progress or not resumed, don't emit
            } else {
                listState.firstVisibleItemIndex // Emit current position when not scrolling and resumed
            }
        }
            .debounce(timeoutMillis = UnreadUiDefaults.SCROLL_DEBOUNCE_MILLIS)
            .collectLatest { index ->
                // Only mark messages as read if we have a valid index (screen is visible and not scrolling)
                if (index != null) {
                    val lastUnreadIndex = findLastUnreadMessageIndex(messages)
                    // If we're at/past the oldest unread, mark the first visible unread message
                    // Since newer messages have HIGHER timestamps, marking a newer message's timestamp
                    // will batch-mark all older messages via SQL: WHERE received_time <= timestamp
                    if (lastUnreadIndex != null && index <= lastUnreadIndex) {
                        val firstVisibleUnread = findFirstVisibleUnreadMessage(messages, index)
                        firstVisibleUnread?.let { currentOnUnreadChange(it.uuid, it.receivedTime) }
                    }
                }
            }
    }
}

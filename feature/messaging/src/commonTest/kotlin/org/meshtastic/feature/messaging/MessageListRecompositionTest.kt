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

import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.meshtastic.core.model.Message
import org.meshtastic.core.model.MessageStatus
import org.meshtastic.core.model.Node
import org.meshtastic.core.testing.TestDataFactory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Recomposition counts of the chat rows. Every row looks its sender up in the node map once per recomposition, so a map
 * that counts lookups counts row recompositions without instrumenting the production composables.
 */
@OptIn(ExperimentalTestApi::class)
class MessageListRecompositionTest {

    private class Lookups {
        var count = 0
    }

    /** A node map that counts the per-row sender lookups. */
    private class CountingNodeMap(private val nodes: Map<Int, Node>, private val lookups: Lookups) :
        Map<Int, Node> by nodes {
        override fun get(key: Int): Node? {
            lookups.count++
            return nodes[key]
        }
    }

    // LazyPagingItems hands pages over on Dispatchers.Main, which a host test has no platform implementation of.
    @BeforeTest fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest fun resetMain() = Dispatchers.resetMain()

    private val nodes = TestDataFactory.createTestNodes(NODES)
    private val ourNode = TestDataFactory.createTestNode(num = OUR_NUM, userId = "!ours", longName = "Me")

    private fun message(uuid: Long, node: Node) = Message(
        text = "message $uuid",
        time = "10:00",
        fromLocal = false,
        status = MessageStatus.RECEIVED,
        snr = 2.5f,
        rssi = 90,
        hopsAway = 0,
        uuid = uuid,
        receivedTime = uuid * 1_000,
        node = node,
        read = true,
        routingError = 0,
        packetId = uuid.toInt(),
        emojis = listOf(),
        replyId = null,
        viaMqtt = false,
    )

    private val messages = (1L..MESSAGES).map { message(it, nodes[(it % NODES).toInt()]) }

    private class Harness(initial: Map<Int, Node>) {
        var nodeMap by mutableStateOf(initial)
        val selectedIds = mutableStateOf(emptySet<Long>())

        /** Screen state the rows do not draw (the filtered-messages count lives in the top bar). */
        var filteredCount by mutableIntStateOf(0)

        /** Anything else that recomposes the screen: a keystroke, a connection-state change. */
        var unrelated by mutableIntStateOf(0)
    }

    private fun ComposeUiTest.setList(harness: Harness) {
        val pages = MutableStateFlow(PagingData.from(messages))
        setContent {
            @Suppress("UNUSED_EXPRESSION")
            harness.unrelated // read, so changing it recomposes this scope like the screen
            val items = pages.collectAsLazyPagingItems()
            MaterialTheme {
                // Built inline on every recomposition, as the screen does.
                MessageListPaged(
                    modifier = Modifier.height(2_000.dp),
                    state = listState(harness, items),
                    handlers = handlers(),
                    quickEmojis = QUICK_EMOJIS.toList(),
                )
            }
        }
        waitForIdle()
    }

    private fun listState(harness: Harness, items: LazyPagingItems<Message>) = MessageListPagedState(
        nodeMap = harness.nodeMap,
        ourNode = ourNode,
        messages = items,
        selectedIds = harness.selectedIds,
        contactKey = "0^all",
        filteredCount = harness.filteredCount,
    )

    private fun handlers() = MessageListHandlers(
        onUnreadChanged = { _, _ -> },
        onSendReaction = { _, _ -> },
        onClickChip = {},
        onDeleteMessages = {},
        onResendMessage = {},
        onReply = {},
    )

    /** Runs [change] and returns how many rows recomposed because of it. */
    private fun ComposeUiTest.rowRecompositions(lookups: Lookups, change: () -> Unit): Int {
        waitForIdle()
        lookups.count = 0
        change()
        waitForIdle()
        return lookups.count
    }

    @Test
    fun screenStateTheRowsDoNotDrawDoesNotRecomposeThem() = runComposeUiTest {
        val lookups = Lookups()
        val harness = Harness(CountingNodeMap(nodes.associateBy { it.num }, lookups))
        setList(harness)

        // Equal state and handler objects (data classes, memoized lambdas) let the list skip: a guard, not a fix.
        val screenRecompositions = rowRecompositions(lookups) { repeat(UPDATES) { harness.unrelated++ } }
        val undrawnStateChange = rowRecompositions(lookups) { harness.filteredCount++ }

        println(
            "MessageListRecompositionTest: $UPDATES screen recompositions -> row recompositions " +
                "$screenRecompositions; filteredCount change -> $undrawnStateChange",
        )
        assertEquals(0, screenRecompositions)
        assertEquals(0, undrawnStateChange, "a state field no row draws recomposed $undrawnStateChange rows")
    }

    @Test
    fun selectingAMessageRecomposesOnlyThatRow() = runComposeUiTest {
        val lookups = Lookups()
        val harness = Harness(CountingNodeMap(nodes.associateBy { it.num }, lookups))
        setList(harness)

        // Entering selection mode changes every row (they all become selectable), so start from inside it.
        harness.selectedIds.value = setOf(1L)
        val selectSecond = rowRecompositions(lookups) { harness.selectedIds.value = setOf(1L, 2L) }

        println("MessageListRecompositionTest: select a 2nd message -> row recompositions $selectSecond")
        assertEquals(1, selectSecond, "selecting one message recomposed $selectSecond rows")
    }

    /** What nearly every packet does to a node: a new last-heard time and signal reading. */
    private fun telemetryUpdate(round: Int) = nodes.map {
        it.copy(lastHeard = 1_000 + round, snr = round.toFloat(), rssi = -round)
    }

    @Test
    fun telemetryOnlyNodeUpdatesDoNotRecomposeTheRows() = runComposeUiTest {
        val lookups = Lookups()
        val harness = Harness(CountingNodeMap(nodes.associateBy { it.num }, lookups))
        setList(harness)
        assertTrue(lookups.count >= MESSAGES, "every row should have looked its sender up once")

        // Before: the screen re-keyed the node list into a fresh map on every node update.
        lookups.count = 0
        repeat(UPDATES) { round ->
            harness.nodeMap = CountingNodeMap(telemetryUpdate(round).associateBy { it.num }, lookups)
            waitForIdle()
        }
        val rebuiltMapRecompositions = lookups.count

        // After: the view model keeps the previous map when nothing a row draws changed.
        lookups.count = 0
        repeat(UPDATES) { round ->
            val previous = harness.nodeMap
            val next = stableMessageNodes(previous, telemetryUpdate(round + UPDATES))
            lookups.count = 0 // the stabilizer's own lookups are not recompositions
            harness.nodeMap = if (next === previous) previous else CountingNodeMap(next, lookups)
            waitForIdle()
        }
        val stableMapRecompositions = lookups.count

        println(
            "MessageListRecompositionTest: $UPDATES telemetry updates, $MESSAGES rows -> row recompositions " +
                "rebuilt map=$rebuiltMapRecompositions stable map=$stableMapRecompositions",
        )
        assertTrue(rebuiltMapRecompositions >= UPDATES * MESSAGES, "baseline should recompose every row")
        assertEquals(0, stableMapRecompositions)
    }

    private companion object {
        const val NODES = 3
        const val MESSAGES = 6L
        const val UPDATES = 10
        const val OUR_NUM = 99
        val QUICK_EMOJIS = listOf("👍", "👎", "😂", "🔥", "❤️", "😮")
    }
}

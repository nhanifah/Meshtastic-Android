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
package org.meshtastic.core.data.repository

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import dev.mokkery.MockMode
import dev.mokkery.answering.returns
import dev.mokkery.every
import dev.mokkery.mock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.meshtastic.core.data.datasource.NodeInfoReadDataSource
import org.meshtastic.core.data.datasource.NodeInfoWriteDataSource
import org.meshtastic.core.database.entity.MyNodeEntity
import org.meshtastic.core.database.entity.NodeEntity
import org.meshtastic.core.database.entity.NodeWithRelations
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.model.Node
import org.meshtastic.core.testing.FakeLocalStatsDataSource
import org.meshtastic.proto.User
import java.lang.management.ManagementFactory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.measureTime

/**
 * `nodeDBbyNum` re-reads every node on any node write, and each emission used to map every row to a fresh [Node]. Seeds
 * [NODE_COUNT] nodes, applies [UPSERTS] single-node updates (each one a full re-read of freshly decoded rows, as Room
 * delivers them), and prints how many [Node] objects each emission allocates and the mapping cost.
 */
class NodeDbMappingBenchmarkTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private val dispatchers = CoroutineDispatchers(main = testDispatcher, io = testDispatcher, default = testDispatcher)
    private val upstream = MutableStateFlow<Map<Int, NodeWithRelations>>(emptyMap())
    private val threadBean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `an upsert of one node maps only that node`() = runTest(testDispatcher) {
        Dispatchers.setMain(testDispatcher)
        val owner =
            object : LifecycleOwner {
                override val lifecycle = LifecycleRegistry(this)
            }
        (owner.lifecycle as LifecycleRegistry).handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        val read: NodeInfoReadDataSource = mock(MockMode.autofill)
        every { read.myNodeInfoFlow() } returns MutableStateFlow<MyNodeEntity?>(null)
        every { read.nodeDBbyNumFlow() } returns upstream
        val write: NodeInfoWriteDataSource = mock(MockMode.autofill)
        val repository = NodeRepositoryImpl(owner.lifecycle, read, write, dispatchers, FakeLocalStatsDataSource())

        val lastHeard = IntArray(NODE_COUNT) { it }
        upstream.value = freshRows(lastHeard)
        var previous: Map<Int, Node> = repository.nodeDBbyNum.value
        assertEquals(NODE_COUNT, previous.size)

        var newNodes = 0
        var bytes = 0L
        var time = Duration.ZERO
        repeat(UPSERTS) { round ->
            lastHeard[round] += 1_000
            val rows = freshRows(lastHeard)
            val before = threadBean.getThreadAllocatedBytes(Thread.currentThread().id)
            time += measureTime { upstream.value = rows }
            bytes += threadBean.getThreadAllocatedBytes(Thread.currentThread().id) - before
            val current = repository.nodeDBbyNum.value
            newNodes += current.count { (num, node) -> previous[num] !== node }
            assertEquals(lastHeard[round], current.getValue(round).lastHeard)
            previous = current
        }

        println(
            "DB-07 benchmark: $NODE_COUNT nodes, $UPSERTS single-node upserts: " +
                "${newNodes / UPSERTS} new Node objects per emission, ${bytes / UPSERTS / 1024} KiB allocated and ${time / UPSERTS} per emission (mapping)",
        )
    }

    /** Every row freshly built, protos included, the way each Room re-query decodes them. */
    private fun freshRows(lastHeard: IntArray): Map<Int, NodeWithRelations> =
        (0 until NODE_COUNT).associateWith { num ->
            val user =
                User.ADAPTER.decode(
                    User.Builder()
                        .also {
                            it.id = "!%08x".format(num)
                            it.long_name = "Node $num"
                            it.short_name = "N$num"
                        }
                        .build()
                        .encode(),
                )
            NodeWithRelations(NodeEntity(num = num, user = user, lastHeard = lastHeard[num]), metadata = null)
        }

    private companion object {
        const val NODE_COUNT = 1_000
        const val UPSERTS = 10
    }
}

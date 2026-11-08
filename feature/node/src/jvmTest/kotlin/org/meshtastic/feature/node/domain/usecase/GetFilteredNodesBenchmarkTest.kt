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
package org.meshtastic.feature.node.domain.usecase

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.model.NodeSortOption
import org.meshtastic.core.testing.FakeNodeRepository
import org.meshtastic.core.testing.TestDataFactory
import org.meshtastic.feature.node.list.NodeFilterState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.measureTime

/**
 * UI-07 evidence: what one filter run costs on a 2,000-node mesh. Multiply by the runs per search (one per keystroke
 * before the debounce, one per pause after it) for the cost of typing a search.
 */
class GetFilteredNodesBenchmarkTest {

    @Test
    fun `one filter run over two thousand nodes`() = runBlocking {
        val repository = FakeNodeRepository()
        repository.setNodes(TestDataFactory.createTestNodes(NODE_COUNT))
        val dispatchers =
            CoroutineDispatchers(io = Dispatchers.IO, main = Dispatchers.IO, default = Dispatchers.Default)
        val useCase = GetFilteredNodesUseCase(repository, dispatchers)
        val filter = NodeFilterState(filterText = "Test", excludeInfrastructure = true, excludeMqtt = true)

        repeat(WARMUP_RUNS) { useCase(filter, NodeSortOption.LAST_HEARD).first() }
        var size = 0
        val elapsed = measureTime {
            repeat(MEASURED_RUNS) { size = useCase(filter, NodeSortOption.LAST_HEARD).first().size }
        }
        println("GetFilteredNodesUseCase: $NODE_COUNT nodes -> ${elapsed / MEASURED_RUNS} per run")

        assertEquals(NODE_COUNT, size)
    }

    private companion object {
        const val NODE_COUNT = 2_000
        const val WARMUP_RUNS = 20
        const val MEASURED_RUNS = 50
    }
}

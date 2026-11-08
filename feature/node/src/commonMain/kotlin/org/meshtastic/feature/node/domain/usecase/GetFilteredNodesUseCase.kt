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

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import org.koin.core.annotation.Single
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.model.Node
import org.meshtastic.core.model.NodeSortOption
import org.meshtastic.core.repository.NodeRepository
import org.meshtastic.feature.node.list.NodeFilterState
import org.meshtastic.feature.node.model.isEffectivelyUnmessageable
import org.meshtastic.proto.Config

@Single
open class GetFilteredNodesUseCase
constructor(
    private val nodeRepository: NodeRepository,
    private val dispatchers: CoroutineDispatchers,
) {
    /**
     * The repository narrows by search text, sort, unknown, online and direct; the rest is decided here, in one pass
     * per row and off the main thread — a mesh can hold thousands of rows and this re-runs on every node update.
     */
    open operator fun invoke(filter: NodeFilterState, sort: NodeSortOption): Flow<List<Node>> = nodeRepository
        .getNodes(
            sort = sort,
            filter = filter.filterText,
            includeUnknown = filter.includeUnknown,
            onlyOnline = filter.onlyOnline,
            onlyDirect = filter.onlyDirect,
        )
        .combine(nodeRepository.myNodeInfo) { list, myNodeInfo ->
            val ourNum = myNodeInfo?.myNodeNum
            // Unique by num, the node list's LazyColumn key: the source can briefly emit a num twice (a num=0
            // placeholder, or a double emission during an active-DB switch). Composite "num_index" keys would avoid
            // the crash too but break animateItem() reorder animations.
            val seen = HashSet<Int>(list.size)
            list.filter { node -> filter.accepts(node, ourNum) && seen.add(node.num) }
        }
        .flowOn(dispatchers.default)

    private fun NodeFilterState.accepts(node: Node, ourNum: Int?): Boolean = node.isIgnored == showIgnored &&
        (!excludeInfrastructure || (node.user.role !in INFRASTRUCTURE_ROLES && !node.isEffectivelyUnmessageable)) &&
        // The raw signing flag, not the version-gated indicator: the filter answers "has the radio verified this
        // node's signature", which is what the badge beside it claims.
        (!onlySigned || node.signsPackets) &&
        (!onlyEncrypted || (node.hasPKC && !node.mismatchKey)) &&
        (!excludeMqtt || !node.viaMqtt) &&
        // The connected node is never unreachable from itself, and both row renderers already exempt it.
        (!excludeUnheard || !node.isUnheardOnCurrentLora || node.num == ourNum)

    private companion object {
        @Suppress("DEPRECATION")
        val INFRASTRUCTURE_ROLES =
            setOf(
                Config.DeviceConfig.Role.ROUTER,
                Config.DeviceConfig.Role.REPEATER,
                Config.DeviceConfig.Role.ROUTER_LATE,
                Config.DeviceConfig.Role.CLIENT_BASE,
            )
    }
}

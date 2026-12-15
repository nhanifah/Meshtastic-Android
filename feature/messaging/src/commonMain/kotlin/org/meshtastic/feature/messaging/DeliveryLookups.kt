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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import org.meshtastic.core.model.ContactKey
import org.meshtastic.core.model.Node
import org.meshtastic.core.model.NodeAddress
import org.meshtastic.core.model.effectiveLongName

/** Name lookups the delivery dialogs share: relay id bytes, node ids, and the conversation's addressed node. */
internal class DeliveryLookups(
    val resolveRelay: (Int) -> ResolvedRelay,
    val nodeName: (String?) -> String?,
    /** The addressed node of a direct-message conversation: whose ack is named, and where a traceroute goes. */
    val recipientNum: Int?,
    val recipientName: String?,
)

@Composable
internal fun rememberDeliveryLookups(
    state: MessageListPagedState,
    nodeMap: Map<Int, Node>,
    liveNodes: () -> List<Node>,
): DeliveryLookups {
    val ourNodeNum = state.ourNode?.num
    val currentLiveNodes by rememberUpdatedState(liveNodes)
    return remember(nodeMap, ourNodeNum, state.contactKey) {
        val nameOf: (Int) -> String? = { num -> nodeMap[num]?.effectiveLongName?.takeIf(String::isNotBlank) }
        val recipientNum = (ContactKey(state.contactKey).address as? NodeAddress.ByNum)?.num
        DeliveryLookups(
            resolveRelay = { relayByte -> resolveRelay(relayByte, currentLiveNodes(), ourNodeNum) },
            nodeName = { id -> NodeAddress.idToNum(id)?.let(nameOf) },
            recipientNum = recipientNum,
            recipientName = recipientNum?.let(nameOf),
        )
    }
}

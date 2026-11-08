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

import org.meshtastic.core.model.Node

/**
 * True when [other] looks the same in a conversation: sender name and chip (both from [Node.user] and the local
 * [Node.displayName]), chip colour (from [Node.num]) and the ignored strike-through. Telemetry, position, SNR and
 * last-heard are not drawn by a message row.
 */
internal fun Node.drawsLike(other: Node): Boolean = this === other ||
    (num == other.num && isIgnored == other.isIgnored && displayName == other.displayName && user == other.user)

/**
 * Keys [nodes] by number for the message rows, keeping [previous]'s instance of every node that still [drawsLike] its
 * update.
 *
 * Nodes are updated on nearly every packet (last heard, SNR, metrics), and a new [Node] there makes each visible row
 * that shows it recompose and re-parse its text. Returns [previous] itself when no node changed how it is drawn, so
 * downstream an identity check is enough to drop the emission. Rows only need the fields [drawsLike] compares, so a
 * kept instance with older telemetry renders identically.
 */
internal fun stableMessageNodes(previous: Map<Int, Node>, nodes: Collection<Node>): Map<Int, Node> {
    var changed = previous.size != nodes.size
    val result = LinkedHashMap<Int, Node>(nodes.size)
    for (node in nodes) {
        val kept = previous[node.num]?.takeIf { it.drawsLike(node) }
        if (kept == null) changed = true
        result[node.num] = kept ?: node
    }
    return if (changed) result else previous
}

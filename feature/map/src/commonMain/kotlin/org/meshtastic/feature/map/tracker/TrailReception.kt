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
package org.meshtastic.feature.map.tracker

import org.meshtastic.core.common.util.latLongToMeter
import org.meshtastic.core.model.Node

/** A trail dot the user tapped: whose trail, and which fix. */
data class SelectedTrailPoint(val nodeNum: Int, val point: TrailPoint)

/** A tapped trail dot with everything its card and its line need. */
data class TrailPointSelection(
    val selected: SelectedTrailPoint,
    val path: ReceptionPath,
    val sender: Node?,
    val ourNode: Node?,
)

/** How a heard fix reached our radio. */
sealed interface ReceptionRoute {
    /** Our own fix: it was sent, not heard. */
    data object Own : ReceptionRoute

    /** It came over MQTT, so there is no radio path to draw. */
    data object Mqtt : ReceptionRoute

    /** The packet does not say how it travelled (older firmware, or a fix logged before this was recorded). */
    data object Unknown : ReceptionRoute

    /** Our radio heard the sender itself. */
    data object Direct : ReceptionRoute

    /**
     * It was relayed, and [relay] is the node that passed it to us last. The firmware records only the low byte of that
     * node's number, so [certain] is false when more than one known node ends in that byte; [relay] is then the one
     * nearest the fix. [relay] is null when no known node ends in it.
     */
    data class Relayed(val relayByte: Int, val relay: Node?, val certain: Boolean) : ReceptionRoute
}

/**
 * What the map shows for a tapped fix: how it reached us, and the dashed line to draw from the fix through the last
 * relay to our radio. [line] holds only the legs whose ends have a known position, so it is empty when there is nothing
 * true to draw.
 */
data class ReceptionPath(
    val route: ReceptionRoute,
    val reception: PointReception?,
    /** Latitude/longitude pairs, starting at the fix. */
    val line: List<Pair<Double, Double>>,
)

/**
 * Works out how [selected] reached our radio ([ourNode]) from what its packet recorded, resolving the last relay
 * against [nodes]. This is only our radio's view: unlike an APRS map, which hears from every iGate, a Meshtastic phone
 * never learns which other nodes heard the same packet.
 */
fun receptionPath(selected: SelectedTrailPoint, nodes: List<Node>, ourNode: Node?): ReceptionPath {
    val point = selected.point
    val reception = point.reception
    val route = route(selected, reception, nodes, ourNode)
    val from = point.latitude to point.longitude
    val us = ourNode?.positionOrNull()
    val line =
        when (route) {
            ReceptionRoute.Direct -> listOfNotNull(from, us)
            is ReceptionRoute.Relayed -> route.relay?.positionOrNull()?.let { listOfNotNull(from, it, us) }.orEmpty()
            else -> emptyList()
        }
    return ReceptionPath(route = route, reception = reception, line = line.takeIf { it.size > 1 }.orEmpty())
}

@Suppress("ReturnCount")
private fun route(
    selected: SelectedTrailPoint,
    reception: PointReception?,
    nodes: List<Node>,
    ourNode: Node?,
): ReceptionRoute {
    if (reception == null) {
        return if (selected.nodeNum == ourNode?.num) ReceptionRoute.Own else ReceptionRoute.Unknown
    }
    val relayByte = reception.relayByte
    return when {
        reception.viaMqtt -> ReceptionRoute.Mqtt

        reception.hopsAway == 0 -> ReceptionRoute.Direct

        // The sender is the last relay when nothing relayed it, whatever the hop count says.
        relayByte != null && relayByte == lowByte(selected.nodeNum) -> ReceptionRoute.Direct

        relayByte != null -> relayed(relayByte, selected, nodes, ourNode)

        else -> ReceptionRoute.Unknown
    }
}

private fun relayed(relayByte: Int, selected: SelectedTrailPoint, nodes: List<Node>, ourNode: Node?): ReceptionRoute {
    val candidates = nodes.filter {
        lowByte(it.num) == relayByte && it.num != selected.nodeNum && it.num != ourNode?.num
    }
    val point = selected.point
    val relay =
        candidates
            .filter { it.validPosition != null }
            .minByOrNull { latLongToMeter(point.latitude, point.longitude, it.latitude, it.longitude) }
            ?: candidates.firstOrNull()
    return ReceptionRoute.Relayed(relayByte = relayByte, relay = relay, certain = candidates.size == 1)
}

private fun Node.positionOrNull(): Pair<Double, Double>? = validPosition?.let { latitude to longitude }

private fun lowByte(nodeNum: Int): Int = nodeNum and LOW_BYTE_MASK

private const val LOW_BYTE_MASK = 0xFF

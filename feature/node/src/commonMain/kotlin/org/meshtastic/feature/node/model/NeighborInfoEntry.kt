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
package org.meshtastic.feature.node.model

import org.meshtastic.core.model.MeshLog

/** One row of the Neighbor Info log. */
sealed interface NeighborInfoEntry {
    /** The log a row's delete action removes. */
    val log: MeshLog

    /** A request we sent, with its response if one came back. */
    data class Requested(override val log: MeshLog, val response: MeshLog?) : NeighborInfoEntry

    /** Neighbor info the node sent unasked: its periodic broadcast, or a reply to someone else's request. */
    data class Received(override val log: MeshLog) : NeighborInfoEntry
}

/**
 * Merges our [requests] with every neighbor info the node sent ([results]), newest first. A result answering one of the
 * requests is folded into that request's row; the rest are rows of their own, so a node heard only through its periodic
 * broadcasts still has a Neighbor Info log.
 */
fun neighborInfoEntries(requests: List<MeshLog>, results: List<MeshLog>): List<NeighborInfoEntry> {
    val requestIds = requests.mapNotNull { it.fromRadio.packet?.id }.filter { it != 0 }.toSet()
    val responses = results.filter { (it.fromRadio.packet?.decoded?.request_id ?: 0) in requestIds }
    val responseByRequestId = responses.associateBy { it.fromRadio.packet?.decoded?.request_id }

    val requested = requests.map { NeighborInfoEntry.Requested(it, responseByRequestId[it.fromRadio.packet?.id]) }
    // On our own node's page the results include the requests we sent out (same sender, same port); those ask for
    // neighbor info rather than carry it.
    val received =
        (results - responses.toSet())
            .filterNot { it.fromRadio.packet?.decoded?.want_response == true }
            .map { NeighborInfoEntry.Received(it) }
    return (requested + received).sortedByDescending { it.log.received_date }
}

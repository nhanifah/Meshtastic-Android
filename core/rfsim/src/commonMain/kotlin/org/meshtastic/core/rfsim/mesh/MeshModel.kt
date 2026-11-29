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
package org.meshtastic.core.rfsim.mesh

import kotlinx.serialization.Serializable

/**
 * How a device role takes part in managed flooding, as implemented by the Meshtastic firmware (master, checked
 * 2026-11-29: `FloodingRouter::isRebroadcaster`, `roleAllowsCancelingDupe`, `perhapsCancelDupe`,
 * `RadioInterface::shouldRebroadcastEarlyLikeRouter`, `getTxDelayMsecWeighted`).
 *
 * @property rebroadcasts false only for CLIENT_MUTE (or rebroadcast_mode NONE, see [MeshNode.rebroadcastEnabled]).
 * @property earlyWindow uses the router contention window `random(0, 2·CW)·slot` instead of the client window.
 * @property cancelsOnDuplicate drops its own pending rebroadcast when it hears someone else rebroadcast the packet.
 * @property lateOnDuplicate on a duplicate, moves the pending rebroadcast to the worst-case client delay instead of
 *   cancelling (ROUTER_LATE, `clampToLateRebroadcastWindow`).
 */
@Serializable
enum class MeshRole(
    val rebroadcasts: Boolean,
    val earlyWindow: Boolean,
    val cancelsOnDuplicate: Boolean,
    val lateOnDuplicate: Boolean,
) {
    CLIENT(true, false, true, false),
    CLIENT_MUTE(false, false, true, false),
    CLIENT_HIDDEN(true, false, true, false),

    /** Never cancels for packets from/to favourites in firmware; favourites are not modelled → client behaviour. */
    CLIENT_BASE(true, false, true, false),
    TRACKER(true, false, true, false),
    SENSOR(true, false, true, false),
    TAK(true, false, true, false),
    TAK_TRACKER(true, false, true, false),
    ROUTER(true, true, false, false),
    ROUTER_LATE(true, false, false, true),

    /** Removed from current firmware; modelled as its last documented behaviour (≤ 2.6): router window, no cancel. */
    REPEATER(true, true, false, false),

    /** Deprecated since 2.3.15; modelled like ROUTER. */
    ROUTER_CLIENT(true, true, false, false),
}

/**
 * A mesh node. [hopLimit] is the hop limit it stamps on packets it originates (firmware default 3, max 7).
 * [rebroadcastEnabled] = false models `rebroadcast_mode = NONE`.
 */
@Serializable
data class MeshNode(
    val id: String,
    val role: MeshRole = MeshRole.CLIENT,
    val hopLimit: Int = DEFAULT_HOP_LIMIT,
    val rebroadcastEnabled: Boolean = true,
) {
    init {
        require(hopLimit in 0..MAX_HOP_LIMIT) { "hop limit must be 0..$MAX_HOP_LIMIT" }
    }

    val isRebroadcaster: Boolean
        get() = role.rebroadcasts && rebroadcastEnabled

    companion object {
        const val DEFAULT_HOP_LIMIT = 3
        const val MAX_HOP_LIMIT = 7
    }
}

/**
 * Pairwise link model, indexed [tx][rx] in node order. [receptionProbability] is the probability a lone packet from tx
 * is decoded at rx (from the physics + reception model); [snrDb] is the mean SNR at rx (NaN = not audible at all). The
 * diagonal is ignored. Links need not be symmetric.
 */
class LinkMatrix(
    val nodeIds: List<String>,
    val receptionProbability: Array<DoubleArray>,
    val snrDb: Array<DoubleArray>,
) {
    init {
        val n = nodeIds.size
        require(nodeIds.toSet().size == n) { "node ids must be unique" }
        require(receptionProbability.size == n && receptionProbability.all { it.size == n }) { "P must be n×n" }
        require(snrDb.size == n && snrDb.all { it.size == n }) { "SNR must be n×n" }
        require(receptionProbability.all { row -> row.all { it.isNaN() || it in 0.0..1.0 } }) { "P must be in 0..1" }
    }

    val size: Int
        get() = nodeIds.size

    fun p(tx: Int, rx: Int): Double = if (tx == rx) 0.0 else receptionProbability[tx][rx].takeIf { !it.isNaN() } ?: 0.0

    fun snr(tx: Int, rx: Int): Double = snrDb[tx][rx]

    fun indexOf(id: String): Int = nodeIds.indexOf(id).also { require(it >= 0) { "unknown node $id" } }
}

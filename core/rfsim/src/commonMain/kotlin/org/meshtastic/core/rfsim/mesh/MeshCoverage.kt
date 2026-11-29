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
 * Per-cell coverage summary for a device placed in the cell. RF coverage (who hears the device directly) and end-to-end
 * delivery (does the packet reach the gateway through the mesh) are separate fields on purpose.
 *
 * @property strongestNodeId node with the highest P(direct), null if none > 0.
 * @property reachableNodes nodes with P(direct) ≥ threshold.
 * @property redundancy rebroadcasting nodes among [reachableNodes] (independent first relays).
 * @property overlap true when ≥ 2 nodes cover the cell at the threshold.
 * @property rfCoverageProbability P(at least one node hears the device) = 1 − Π(1 − P_n), assuming independent links.
 * @property estimatedHopsToGateway Meshtastic "hops away" at the gateway (0 = gateway hears the device directly), via
 *   the best reachable node and that node's expected hops; null when no reachable node reaches the gateway.
 * @property networkDeliveryProbability end-to-end delivery to the gateway, null when not computed.
 */
@Serializable
data class CellCoverage(
    val strongestNodeId: String?,
    val strongestProbability: Double,
    val reachableNodes: Int,
    val redundancy: Int,
    val overlap: Boolean,
    val rfCoverageProbability: Double,
    val estimatedHopsToGateway: Double?,
    val networkDeliveryProbability: Double?,
)

/** Cell-level helpers combining per-cell direct-link probabilities with the mesh. */
object MeshCoverage {
    private const val CELL_NODE_ID = "\u0000cell"

    /**
     * Summarises a cell from its per-node direct reception probabilities [pDirect] (node id → P) and, optionally, a
     * [flood] result containing every node as a source plus the [gatewayId].
     *
     * The delivery estimate here, 1 − Π_n(1 − P_n · D(n→gw)) (gateway: D = 1), assumes independent first hops and
     * ignores duplicate suppression and collisions; use [simulateCellDelivery] for the flood-faithful number.
     */
    fun evaluateCell(
        pDirect: Map<String, Double>,
        nodes: List<MeshNode>,
        threshold: Double = 0.5,
        flood: FloodResult? = null,
        gatewayId: String? = null,
    ): CellCoverage {
        val byId = nodes.associateBy { it.id }
        val strongest = pDirect.entries.filter { it.value > 0 }.maxWithOrNull(compareBy({ it.value }, { it.key }))
        val reachable = pDirect.filter { it.value >= threshold }.keys
        val gw = gatewayId?.takeIf { flood != null }
        val toGw: (String) -> Double = { id -> if (id == gw) 1.0 else flood?.delivery(id, gw ?: id) ?: 0.0 }
        val hops = gw?.let { g ->
            reachable
                .mapNotNull { id ->
                    if (id == g) {
                        0.0
                    } else {
                        flood?.expectedHops(flood.nodeIds.indexOf(id), flood.nodeIds.indexOf(g))?.plus(1)
                    }
                }
                .minOrNull()
        }
        return CellCoverage(
            strongestNodeId = strongest?.key,
            strongestProbability = strongest?.value ?: 0.0,
            reachableNodes = reachable.size,
            redundancy = reachable.count { byId[it]?.isRebroadcaster == true },
            overlap = reachable.size >= 2,
            rfCoverageProbability = 1 - pDirect.values.fold(1.0) { acc, p -> acc * (1 - p.coerceIn(0.0, 1.0)) },
            estimatedHopsToGateway = hops,
            networkDeliveryProbability =
            gw?.let {
                1 - pDirect.entries.fold(1.0) { acc, (id, p) -> acc * (1 - p.coerceIn(0.0, 1.0) * toGw(id)) }
            },
        )
    }

    /**
     * End-to-end delivery from a device in the cell to [gatewayId] by flood simulation: the device is added as a
     * CLIENT_MUTE source with [deviceHopLimit], uplink P/SNR from [pUp]/[snrUpDb] (device → node) and downlink from
     * [pDown]/[snrDownDb] (node → device, used only for interference/CAD at the device).
     */
    @Suppress("LongParameterList")
    fun simulateCellDelivery(
        nodes: List<MeshNode>,
        links: LinkMatrix,
        pUp: Map<String, Double>,
        snrUpDb: Map<String, Double>,
        gatewayId: String,
        config: FloodConfig,
        deviceHopLimit: Int = MeshNode.DEFAULT_HOP_LIMIT,
        pDown: Map<String, Double> = emptyMap(),
        snrDownDb: Map<String, Double> = emptyMap(),
    ): Double {
        val n = nodes.size
        val ids = links.nodeIds + CELL_NODE_ID
        val p =
            Array(n + 1) { i ->
                DoubleArray(n + 1) { j ->
                    when {
                        i < n && j < n -> links.p(i, j)
                        i == n && j < n -> pUp[ids[j]] ?: 0.0
                        i < n && j == n -> pDown[ids[i]] ?: 0.0
                        else -> 0.0
                    }
                }
            }
        val s =
            Array(n + 1) { i ->
                DoubleArray(n + 1) { j ->
                    when {
                        i < n && j < n -> links.snr(i, j)
                        i == n && j < n -> snrUpDb[ids[j]] ?: Double.NaN
                        i < n && j == n -> snrDownDb[ids[i]] ?: Double.NaN
                        else -> Double.NaN
                    }
                }
            }
        val device = MeshNode(CELL_NODE_ID, MeshRole.CLIENT_MUTE, deviceHopLimit)
        val result = FloodSimulator.simulate(nodes + device, LinkMatrix(ids, p, s), config, listOf(CELL_NODE_ID))
        return result.delivery(CELL_NODE_ID, gatewayId)
    }
}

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
@file:Suppress("MagicNumber")

package org.meshtastic.core.rfsim.engine

import kotlinx.coroutines.CoroutineDispatcher
import org.meshtastic.core.rfsim.lora.LoraPhy
import org.meshtastic.core.rfsim.mesh.CellCoverage
import org.meshtastic.core.rfsim.mesh.ContentionWindow
import org.meshtastic.core.rfsim.mesh.FloodConfig
import org.meshtastic.core.rfsim.mesh.FloodResult
import org.meshtastic.core.rfsim.mesh.FloodSimulator
import org.meshtastic.core.rfsim.mesh.LinkMatrix
import org.meshtastic.core.rfsim.mesh.MeshCoverage
import org.meshtastic.core.rfsim.mesh.MeshNode
import org.meshtastic.core.rfsim.model.Scene

/** One transmitter of a multi-node run: its RF setup and its mesh role. */
class MeshTransmitter(val transmitter: TransmitterConfig, val node: MeshNode) {
    init {
        require(transmitter.id == node.id) { "transmitter id ${transmitter.id} must equal node id ${node.id}" }
    }
}

/**
 * Multi-node coverage. **RF coverage** (who is heard where) and **network delivery** (what managed flooding achieves)
 * are kept separate:
 *
 * * Per node, one [CoverageSimulation] on a common [CoverageGrid] (refinement off, so every node is sampled at the same
 *   cell centres). Per cell: the strongest node (highest reception probability, then RSSI), the reachable nodes (P ≥
 *   threshold), redundancy (reachable rebroadcasters), overlap, and RF coverage 1 − Π(1 − Pₙ), through
 *   [MeshCoverage.evaluateCell].
 * * Node-to-node links come from [PointPredictor] with each node's own antenna and height at both ends (the receiving
 *   node uses the base config's receiver noise figure and chipset). The reception-probability / SNR matrix feeds
 *   [FloodSimulator]; the per-cell network delivery to the gateway is the uplink (device → node, reciprocal path gain
 *   with the device's TX power) combined with the flood's node → gateway delivery (independence approximation of
 *   [MeshCoverage.evaluateCell]).
 */
class MultiNodeCoverage(
    val scene: Scene,
    val base: SimulationConfig,
    val nodes: List<MeshTransmitter>,
    val calibration: EngineCalibration? = null,
    val threshold: Double = 0.5,
    val packetBytes: Int = DEFAULT_PACKET_BYTES,
) {
    val grid: CoverageGrid =
        CoverageGrid.covering(nodes.map { it.transmitter.position to base.radiusM }, base.effectiveCellSizeM, 0)

    private fun configFor(t: TransmitterConfig) = base.copy(transmitter = t, refinementLevels = 0)

    /** Node-to-node link matrix: [tx][rx] reception probability and median SNR (NaN = no terrain data). */
    fun linkMatrix(): LinkMatrix {
        val n = nodes.size
        val p = Array(n) { DoubleArray(n) }
        val snr = Array(n) { DoubleArray(n) { Double.NaN } }
        for (a in 0 until n) {
            val ta = nodes[a].transmitter
            for (b in 0 until n) {
                if (a == b) continue
                val tb = nodes[b].transmitter
                val rx =
                    base.receiver.copy(heightAglM = tb.heightAglM, antenna = tb.antenna, cableLossDb = tb.cableLossDb)
                val pred =
                    PointPredictor(scene, configFor(ta).copy(receiver = rx), calibration)
                        .predict(tb.position, rxHeightAglM = heightAgl(tb))
                p[a][b] = pred?.link?.receptionProbability ?: 0.0
                snr[a][b] = pred?.link?.snrDb ?: Double.NaN
            }
        }
        return LinkMatrix(nodes.map { it.node.id }, p, snr)
    }

    /** Flood Monte Carlo over the node mesh (airtime of [packetBytes] with the base modem). */
    fun flood(links: LinkMatrix = linkMatrix(), trials: Int = DEFAULT_TRIALS): FloodResult {
        val m = base.modem.modulation()
        val config =
            FloodConfig(
                airtimeMs = LoraPhy.airtimeMs(m, packetBytes),
                slotTimeMs = ContentionWindow.slotTimeMs(m.spreadingFactor, m.bandwidthHz / 1_000.0),
                trials = trials,
                seed = base.seed,
            )
        return FloodSimulator.simulate(nodes.map { it.node }, links, config)
    }

    /** Runs every node's RF coverage on the common grid, then combines per cell. */
    suspend fun compute(dispatcher: CoroutineDispatcher, gatewayId: String? = null): MultiNodeResult {
        val perNode = nodes.map { n ->
            CoverageSimulation(scene, configFor(n.transmitter), calibration, grid).compute(dispatcher)
        }
        val flood = gatewayId?.let { flood() }
        val medians = perNode.map { it.raster.layer(RasterLayer.MEDIAN_RSSI_DBM) }
        val probs = perNode.map { it.raster.layer(RasterLayer.RECEPTION_PROBABILITY) }
        val uplink = perNode.map { uplinkProbability(it) }
        val cells = arrayOfNulls<CellCoverage>(grid.size)
        val strongest = IntArray(grid.size) { -1 }
        for (idx in 0 until grid.size) {
            val heard = nodes.indices.filter { !probs[it][idx].isNaN() }
            if (heard.isEmpty()) continue
            val pDown = heard.associate { nodes[it].node.id to probs[it][idx].toDouble() }
            val best = heard.maxWith(compareBy({ probs[it][idx] }, { medians[it][idx] }))
            strongest[idx] = best
            val rf = MeshCoverage.evaluateCell(pDown, nodes.map { it.node }, threshold)
            val net = flood?.let { f ->
                val pUp = heard.associate { nodes[it].node.id to (uplink[it]?.get(idx)?.toDouble() ?: 0.0) }
                MeshCoverage.evaluateCell(pUp, nodes.map { it.node }, threshold, f, gatewayId)
            }
            cells[idx] =
                rf.copy(
                    estimatedHopsToGateway = net?.estimatedHopsToGateway,
                    networkDeliveryProbability = net?.networkDeliveryProbability,
                )
        }
        return MultiNodeResult(grid, nodes.map { it.node.id }, perNode, cells.toList(), strongest, flood)
    }

    /** Device → node probability per cell from the stored path gain (reciprocal), or null without a device TX power. */
    private fun uplinkProbability(r: CoverageResult): FloatArray? {
        val devTx = base.receiver.txPowerDbm ?: return null
        val t = r.config.transmitter
        val ev = LinkEvaluator(r.config, calibration)
        val gain = r.raster.layer(RasterLayer.PATH_GAIN_DB)
        val n = ev.sensitivity.noiseFloorDbm
        val threshold = ev.sensitivity.dbm - n
        return FloatArray(gain.size) { i ->
            if (gain[i].isNaN()) {
                Float.NaN
            } else {
                val rssi = devTx - base.receiver.cableLossDb - t.cableLossDb + gain[i]
                base.modem.reception.probability(rssi - n, threshold).toFloat()
            }
        }
    }

    private fun heightAgl(t: TransmitterConfig): Double =
        ResolvedTransmitter.resolve(scene, t)?.heightAglM ?: t.heightAglM

    companion object {
        const val DEFAULT_PACKET_BYTES = 32
        const val DEFAULT_TRIALS = 500
    }
}

/**
 * Per-cell multi-node summary on [grid] (row-major, null = no node computed there). [strongestNode] holds the index
 * into [nodeIds] (−1 none). [cells] carry RF coverage and, with a gateway, the network-level delivery estimate.
 */
class MultiNodeResult(
    val grid: CoverageGrid,
    val nodeIds: List<String>,
    val perNode: List<CoverageResult>,
    val cells: List<CellCoverage?>,
    val strongestNode: IntArray,
    val flood: FloodResult?,
)

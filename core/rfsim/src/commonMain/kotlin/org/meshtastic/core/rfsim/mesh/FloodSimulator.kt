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
import kotlin.random.Random

/**
 * Simulation settings.
 *
 * @property airtimeMs time on air of one packet (from the LoRa airtime model for the preset and payload).
 * @property slotTimeMs contention slot, see [ContentionWindow.slotTimeMs].
 * @property captureThresholdDb a packet overlapping others at a receiver survives only if its SNR exceeds the power sum
 *   of the overlapping audible packets by this much (co-SF capture; ≈ 6 dB, Croce et al. 2018, "Impact of LoRa
 *   imperfect orthogonality", IEEE Commun. Lett. 22(4), Table I co-SF SIR threshold). Timing of the overlap is ignored.
 * @property interfererMinSnrDb an overlapping transmission counts as interference / makes CAD report "busy" only when
 *   its SNR at the node is at least this (dB). NaN-SNR links never interfere.
 * @property channelUtilizationPct utilization used for the CAD re-delay window (firmware `getTxDelayMsec`).
 */
@Serializable
data class FloodConfig(
    val airtimeMs: Double,
    val slotTimeMs: Double,
    val trials: Int = 1000,
    val seed: Long = 1L,
    val captureThresholdDb: Double = 6.0,
    val interfererMinSnrDb: Double = DEFAULT_INTERFERER_MIN_SNR_DB,
    val channelUtilizationPct: Double = 0.0,
    val maxEventsPerFlood: Int = 1_000_000,
) {
    init {
        require(airtimeMs > 0 && slotTimeMs >= 0 && trials > 0) { "invalid flood config" }
    }

    companion object {
        /** Lowest LoRa demodulation SNR among the presets (SF12, −20 dB, Semtech SX1276 datasheet Table 13). */
        const val DEFAULT_INTERFERER_MIN_SNR_DB = -20.0
    }
}

/** One transmission in a flood. [hopLimit] is the value in the transmitted header. */
@Serializable
data class TransmissionRecord(val nodeIndex: Int, val startMs: Double, val endMs: Double, val hopLimit: Int)

/** Outcome of a single flood. [hopsTaken] = hop_start − hop_limit of the first decoded copy, −1 if not delivered. */
class FloodTrace(
    val sourceIndex: Int,
    val delivered: BooleanArray,
    val hopsTaken: IntArray,
    val transmissions: List<TransmissionRecord>,
) {
    val airtimeMs: Double
        get() = transmissions.sumOf { it.endMs - it.startMs }
}

/**
 * Monte Carlo of Meshtastic managed flooding for one broadcast packet per trial, by discrete events:
 *
 * 1. The source transmits at t = 0 with its hop limit.
 * 2. Each receiver decodes a transmission with its link probability, unless it was itself transmitting during it (half
 *    duplex) or an overlapping audible transmission breaks capture ([FloodConfig.captureThresholdDb]).
 * 3. On the first decode a rebroadcasting node with hop_limit > 0 schedules a rebroadcast with hop_limit − 1 after the
 *    SNR-weighted contention delay of its role ([ContentionWindow]). Later copies are duplicates: CLIENT-like roles
 *    cancel their pending rebroadcast, ROUTER/REPEATER keep it, ROUTER_LATE moves it to the late window.
 * 4. Before sending, a node whose channel is busy (CAD) re-draws a delay and tries again.
 *
 * This is not shortest-path routing: delivery emerges from the random draws, cancellations and collisions.
 * Deterministic for a given [FloodConfig.seed].
 */
object FloodSimulator {
    fun simulate(
        nodes: List<MeshNode>,
        links: LinkMatrix,
        config: FloodConfig,
        sourceIds: List<String>? = null,
    ): FloodResult {
        require(nodes.map { it.id } == links.nodeIds) { "nodes and link matrix must share node order" }
        val n = nodes.size
        val sources = sourceIds?.map(links::indexOf) ?: (0 until n).toList()
        val delivered = Array(n) { IntArray(n) }
        val hops = Array(n) { Array(n) { IntArray(MeshNode.MAX_HOP_LIMIT + 1) } }
        val txCount = DoubleArray(n)
        val airtime = DoubleArray(n)
        val rnd = Random(config.seed)
        for (src in sources) {
            repeat(config.trials) {
                val trace = floodOnce(nodes, links, config, src, rnd)
                for (j in 0 until n) {
                    if (trace.delivered[j]) {
                        delivered[src][j]++
                        hops[src][j][trace.hopsTaken[j]]++
                    }
                }
                txCount[src] += trace.transmissions.size.toDouble()
                airtime[src] += trace.airtimeMs
            }
        }
        val t = config.trials.toDouble()
        return FloodResult(
            nodeIds = links.nodeIds,
            sources = sources,
            trials = config.trials,
            deliveryProbability = Array(n) { s -> DoubleArray(n) { d -> if (s == d) 1.0 else delivered[s][d] / t } },
            hopHistogram = hops,
            meanTransmissions = DoubleArray(n) { txCount[it] / t },
            meanAirtimeMs = DoubleArray(n) { airtime[it] / t },
        )
    }

    /** One flood from [source]; draws from [rnd]. */
    fun floodOnce(
        nodes: List<MeshNode>,
        links: LinkMatrix,
        config: FloodConfig,
        source: Int,
        rnd: Random,
    ): FloodTrace = FloodRun(nodes, links, config, source, rnd).run()
}

/** Aggregated Monte Carlo result. Arrays are indexed [source][destination] in [nodeIds] order. */
class FloodResult(
    val nodeIds: List<String>,
    val sources: List<Int>,
    val trials: Int,
    /** End-to-end delivery probability; rows of non-simulated sources are 0 except the diagonal. */
    val deliveryProbability: Array<DoubleArray>,
    /** Count of deliveries per hops taken (0 = heard directly). */
    val hopHistogram: Array<Array<IntArray>>,
    val meanTransmissions: DoubleArray,
    val meanAirtimeMs: DoubleArray,
) {
    fun delivery(src: String, dst: String): Double = deliveryProbability[nodeIds.indexOf(src)][nodeIds.indexOf(dst)]

    /** P(hops = h | delivered); empty when never delivered. */
    fun hopDistribution(src: Int, dst: Int): Map<Int, Double> {
        val h = hopHistogram[src][dst]
        val total = h.sum()
        if (total == 0) return emptyMap()
        return h.withIndex().filter { it.value > 0 }.associate { it.index to it.value.toDouble() / total }
    }

    fun expectedHops(src: Int, dst: Int): Double? =
        hopDistribution(src, dst).takeIf { it.isNotEmpty() }?.entries?.sumOf { it.key * it.value }

    /**
     * Mesh-wide channel utilization (% of time some flood is on air) if each simulated source originates
     * [packetsPerHourPerNode] broadcasts per hour: Σ_src rate · E[airtime per flood] / 3.6e6 ms · 100. An upper bound
     * on what any single node hears, since not every node hears every transmission.
     */
    fun channelUtilizationPct(packetsPerHourPerNode: Double): Double =
        sources.sumOf { packetsPerHourPerNode * meanAirtimeMs[it] } / MS_PER_HOUR * PERCENT

    private companion object {
        const val MS_PER_HOUR = 3_600_000.0
        const val PERCENT = 100.0
    }
}

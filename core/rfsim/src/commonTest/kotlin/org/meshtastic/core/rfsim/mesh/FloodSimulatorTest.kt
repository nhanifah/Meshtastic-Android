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

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FloodSimulatorTest {
    /** LongFast slot (28 ms) and a 1 s packet. */
    private val config = FloodConfig(airtimeMs = 1000.0, slotTimeMs = 28.0, trials = 200, seed = 42)

    /** Builds a link matrix from symmetric edges (P, SNR); missing pairs are inaudible. */
    private fun links(ids: List<String>, vararg edges: Triple<String, String, Pair<Double, Double>>): LinkMatrix {
        val n = ids.size
        val p = Array(n) { DoubleArray(n) }
        val s = Array(n) { DoubleArray(n) { Double.NaN } }
        for ((a, b, v) in edges) {
            val i = ids.indexOf(a)
            val j = ids.indexOf(b)
            p[i][j] = v.first
            p[j][i] = v.first
            s[i][j] = v.second
            s[j][i] = v.second
        }
        return LinkMatrix(ids, p, s)
    }

    private val abc = listOf("A", "B", "C")
    private val line = links(abc, Triple("A", "B", 1.0 to 0.0), Triple("B", "C", 1.0 to 0.0))

    @Test
    fun contentionWindowMatchesFirmware() {
        // LongFast SF11 / 250 kHz: 2.5 · 2048/250 + 7.6 = 28.08 → uint32 28 ms.
        assertEquals(28.0, ContentionWindow.slotTimeMs(11, 250.0))
        // getCWsize: map(snr, −20, 10, 3, 8): −20 → 3, 10 → 8, −5 → (15·5)/30 + 3 = 5 (integer division).
        assertEquals(3, ContentionWindow.cwSize(-20.0))
        assertEquals(8, ContentionWindow.cwSize(10.0))
        assertEquals(5, ContentionWindow.cwSize(-5.0))
        assertEquals(8, ContentionWindow.cwSize(25.0), "clamped")
        // Weaker SNR → earlier slot for clients; routers always before any client.
        val weak = ContentionWindow.delayBoundsMs(MeshRole.CLIENT, -20.0, 28.0)
        val strong = ContentionWindow.delayBoundsMs(MeshRole.CLIENT, 10.0, 28.0)
        val router = ContentionWindow.delayBoundsMs(MeshRole.ROUTER, 10.0, 28.0)
        assertTrue(weak.endInclusive < strong.endInclusive)
        assertTrue(router.endInclusive < weak.start)
        val rnd = Random(1)
        repeat(100) {
            assertTrue(
                ContentionWindow.rebroadcastDelayMs(MeshRole.CLIENT, -5.0, 28.0, rnd) in
                    ContentionWindow.delayBoundsMs(MeshRole.CLIENT, -5.0, 28.0),
            )
        }
    }

    @Test
    fun lineOfThreeDeliversViaMiddle() {
        val nodes = abc.map { MeshNode(it) }
        val r = FloodSimulator.simulate(nodes, line, config, listOf("A"))
        assertEquals(1.0, r.delivery("A", "B"))
        assertEquals(1.0, r.delivery("A", "C"))
        assertEquals(mapOf(1 to 1.0), r.hopDistribution(0, 2))
        assertEquals(0.0, r.expectedHops(0, 1))
        // A sends, B relays; C hears B's packet with hop_limit 1 and relays once more (B hears it as a duplicate).
        assertEquals(3.0, r.meanTransmissions[0])
    }

    @Test
    fun clientMuteDoesNotRelay() {
        val nodes = listOf(MeshNode("A"), MeshNode("B", MeshRole.CLIENT_MUTE), MeshNode("C"))
        val r = FloodSimulator.simulate(nodes, line, config, listOf("A"))
        assertEquals(1.0, r.delivery("A", "B"))
        assertEquals(0.0, r.delivery("A", "C"))
        val noneMode = listOf(MeshNode("A"), MeshNode("B", rebroadcastEnabled = false), MeshNode("C"))
        assertEquals(0.0, FloodSimulator.simulate(noneMode, line, config, listOf("A")).delivery("A", "C"))
    }

    @Test
    fun hopLimitZeroStopsRelay() {
        val nodes = listOf(MeshNode("A", hopLimit = 0), MeshNode("B"), MeshNode("C"))
        val r = FloodSimulator.simulate(nodes, line, config, listOf("A"))
        assertEquals(1.0, r.delivery("A", "B"))
        assertEquals(0.0, r.delivery("A", "C"))
        assertEquals(1.0, r.meanTransmissions[0])
    }

    @Test
    fun hopLimitBoundsChainLength() {
        val ids = listOf("A", "B", "C", "D", "E")
        val chain = links(ids, *ids.zipWithNext { a, b -> Triple(a, b, 1.0 to 0.0) }.toTypedArray())
        val nodes = ids.map { MeshNode(it, hopLimit = 2) }
        val r = FloodSimulator.simulate(nodes, chain, config, listOf("A"))
        // hop_start 2: B (0 hops) and C (1) relay, D receives with hop_limit 0 and stops; E unreachable.
        assertEquals(1.0, r.delivery("A", "D"))
        assertEquals(0.0, r.delivery("A", "E"))
        assertEquals(mapOf(2 to 1.0), r.hopDistribution(0, 3))
    }

    /** A heard by B and C, which hear each other. */
    private val triangle =
        links(
            abc,
            Triple("A", "B", 1.0 to 0.0),
            Triple("A", "C", 1.0 to 0.0),
            Triple("B", "C", 1.0 to 0.0),
        )

    @Test
    fun clientsCancelOnDuplicateRoutersDoNot() {
        val clients = FloodSimulator.simulate(abc.map { MeshNode(it) }, triangle, config, listOf("A"))
        // A + exactly one of B/C: the other hears that rebroadcast while waiting (or CAD-defers) and cancels.
        assertEquals(2.0, clients.meanTransmissions[0])
        val routers = listOf(MeshNode("A"), MeshNode("B", MeshRole.ROUTER), MeshNode("C", MeshRole.ROUTER))
        assertEquals(3.0, FloodSimulator.simulate(routers, triangle, config, listOf("A")).meanTransmissions[0])
        val late = listOf(MeshNode("A"), MeshNode("B", MeshRole.ROUTER_LATE), MeshNode("C", MeshRole.ROUTER_LATE))
        assertEquals(3.0, FloodSimulator.simulate(late, triangle, config, listOf("A")).meanTransmissions[0])
    }

    /** Hidden terminals: B and C (routers, deaf to each other) both relay A's packet to D during the same airtime. */
    private fun hidden(snrB: Double, snrC: Double) = links(
        listOf("A", "B", "C", "D"),
        Triple("A", "B", 1.0 to 0.0),
        Triple("A", "C", 1.0 to 0.0),
        Triple("B", "D", 1.0 to snrB),
        Triple("C", "D", 1.0 to snrC),
    )

    @Test
    fun overlappingRelaysCollideUnlessCaptured() {
        val nodes = listOf(MeshNode("A"), MeshNode("B", MeshRole.ROUTER), MeshNode("C", MeshRole.ROUTER), MeshNode("D"))
        val cfg = config.copy(airtimeMs = 10_000.0)
        // Equal power: SIR 0 dB < 6 dB capture threshold → lost.
        assertEquals(0.0, FloodSimulator.simulate(nodes, hidden(0.0, 0.0), cfg, listOf("A")).delivery("A", "D"))
        // 10 dB stronger copy is captured.
        assertEquals(1.0, FloodSimulator.simulate(nodes, hidden(5.0, -5.0), cfg, listOf("A")).delivery("A", "D"))
    }

    @Test
    fun deterministicWithSeed() {
        val lossy =
            links(
                abc,
                Triple("A", "B", 0.6 to -5.0),
                Triple("B", "C", 0.6 to -5.0),
                Triple("A", "C", 0.2 to -15.0),
            )
        val nodes = abc.map { MeshNode(it) }
        val a = FloodSimulator.simulate(nodes, lossy, config)
        val b = FloodSimulator.simulate(nodes, lossy, config)
        for (i in abc.indices) assertContentEquals(a.deliveryProbability[i], b.deliveryProbability[i])
        assertContentEquals(a.meanAirtimeMs, b.meanAirtimeMs)
        val c = FloodSimulator.simulate(nodes, lossy, config.copy(seed = 43))
        assertTrue((0 until 3).any { !a.deliveryProbability[it].contentEquals(c.deliveryProbability[it]) })
        // Relaying lifts A→C above its 0.2 direct probability: 1 − 0.8·(1 − 0.36) ≈ 0.49 without contention effects.
        assertTrue(a.delivery("A", "C") in 0.35..0.6, "A→C ${a.delivery("A", "C")}")
    }

    @Test
    fun channelUtilizationFromAirtime() {
        val r = FloodSimulator.simulate(abc.map { MeshNode(it) }, line, config, listOf("A"))
        // 3 transmissions × 1 s per flood, 12 floods/hour → 36 s/h = 1 %.
        assertEquals(1.0, r.channelUtilizationPct(12.0), 1e-9)
    }

    @Test
    fun graphRedundancyIsolationAndPaths() {
        val ids = listOf("A", "B", "C", "D", "E", "F")
        val l =
            links(
                ids,
                Triple("A", "B", 0.9 to 0.0),
                Triple("A", "C", 0.8 to 0.0),
                Triple("B", "D", 0.9 to 0.0),
                Triple("C", "D", 0.7 to 0.0),
                Triple("E", "D", 0.9 to 0.0),
            )
        val nodes = ids.map { MeshNode(it, if (it == "E") MeshRole.CLIENT_MUTE else MeshRole.CLIENT) }
        val g = MeshGraph(nodes, l, 0.5)
        // D is fed by B, C and E; E is mute → 2 relays.
        assertEquals(2, g.redundancy(3))
        assertEquals(listOf("F"), g.isolatedNodes())
        assertEquals(setOf(1, 2, 3), g.relayAssistedReachable(0, hopLimit = 1))
        assertEquals(setOf(1, 2), g.relayAssistedReachable(0, hopLimit = 0))
        val paths = g.relayPaths(0, 3)
        assertEquals(listOf("A", "B", "D"), paths.first().nodeIds)
        assertEquals(0.81, paths.first().linkProbabilityProduct, 1e-12)
        assertEquals(2, paths.size)
    }

    @Test
    fun cellCoverageSeparatesRfFromDelivery() {
        val nodes = abc.map { MeshNode(it) }
        val flood = FloodSimulator.simulate(nodes, line, config)
        val cell = MeshCoverage.evaluateCell(mapOf("A" to 0.9, "B" to 0.0, "C" to 0.0), nodes, 0.5, flood, "C")
        assertEquals("A", cell.strongestNodeId)
        assertEquals(1, cell.reachableNodes)
        assertEquals(false, cell.overlap)
        assertEquals(0.9, cell.rfCoverageProbability, 1e-12)
        assertEquals(0.9, cell.networkDeliveryProbability ?: -1.0, 1e-12)
        // Device → A (relay, 1) → B (relay, 2): the gateway C sees it 2 hops away.
        assertEquals(2.0, cell.estimatedHopsToGateway)
        val empty = MeshCoverage.evaluateCell(mapOf("A" to 0.0), nodes)
        assertNull(empty.strongestNodeId)
        assertNull(empty.networkDeliveryProbability)
        val sim = MeshCoverage.simulateCellDelivery(nodes, line, mapOf("A" to 1.0), mapOf("A" to 0.0), "C", config)
        assertEquals(1.0, sim)
        val up = mapOf("A" to 1.0)
        val snr = mapOf("A" to 0.0)
        val tooFar = MeshCoverage.simulateCellDelivery(nodes, line, up, snr, "C", config, deviceHopLimit = 1)
        assertEquals(0.0, tooFar)
    }
}

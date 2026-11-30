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
package org.meshtastic.core.rfsim.engine

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.meshtastic.core.rfsim.mesh.MeshNode
import org.meshtastic.core.rfsim.mesh.MeshRole
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

@Suppress("InjectDispatcher")
class CoverageSimulationTest {
    private val fx = EngineFixtures
    private val dispatcher = Dispatchers.Default

    @Test
    fun sameSeedGivesIdenticalRastersAndMonteCarloDependsOnSeed() = runTest(timeout = 120.seconds) {
        val scene = fx.scene(listOf(fx.box("b", 40.0, -20.0, 60.0, 20.0, 20.0)))
        val cfg = fx.config(radiusM = 100.0, mode = SimulationMode.HIGH_ACCURACY, cellM = 20.0, levels = 1)
        val a = withContext(dispatcher) { CoverageSimulation(scene, cfg).compute(dispatcher) }
        val b = withContext(dispatcher) { CoverageSimulation(scene, cfg).compute(dispatcher) }
        val c = withContext(dispatcher) { CoverageSimulation(scene, cfg.copy(seed = 99)).compute(dispatcher) }
        for (layer in RasterLayer.entries) {
            assertContentEquals(a.raster.layer(layer), b.raster.layer(layer), layer.name)
        }
        assertFalse(
            a.raster.layer(RasterLayer.P10_RSSI_DBM).contentEquals(c.raster.layer(RasterLayer.P10_RSSI_DBM)),
        )
    }

    @Test
    fun rasterIsNaNOutsideRadiusAndWhereTerrainHasNoData() = runTest(timeout = 120.seconds) {
        val terrain = EngineFixtures.PartialTerrain(xM = 100.0)
        val scene = fx.scene(emptyList(), terrain = terrain)
        val cfg = fx.config(radiusM = 200.0, cellM = 25.0)
        val r = withContext(dispatcher) { CoverageSimulation(scene, cfg).compute(dispatcher) }
        val g = r.grid
        val median = r.raster.layer(RasterLayer.MEDIAN_RSSI_DBM)
        var inside = 0
        for (j in 0 until g.rows) {
            for (i in 0 until g.cols) {
                val c = g.centerXY(i, j)
                val v = median[g.index(i, j)]
                when {
                    sqrt(c.x * c.x + c.y * c.y) > cfg.radiusM -> assertTrue(v.isNaN(), "outside radius at $i,$j")

                    fx.frame().toLocal(g.cellCenter(i, j)).x > 100.0 + 1.0 ->
                        assertTrue(v.isNaN(), "no DEM at $i,$j")

                    fx.frame().toLocal(g.cellCenter(i, j)).x < 100.0 - 1.0 -> {
                        assertFalse(v.isNaN(), "computed at $i,$j")
                        inside++
                    }
                }
            }
        }
        assertTrue(inside > 50)
        assertTrue(r.stats.noDataSamples > 0)
    }

    @Test
    fun refinementOnlyAddsSamplesAndKeepsEveryCoarseOne() = runTest(timeout = 120.seconds) {
        val scene = fx.scene(listOf(fx.box("b", 100.0, -30.0, 130.0, 30.0, 25.0)))
        val cfg = fx.config(radiusM = 400.0, cellM = 25.0, levels = 2)
        val sim = CoverageSimulation(scene, cfg)
        val events = mutableListOf<CoverageEvent>()
        withContext(dispatcher) { sim.run(dispatcher).collect { events += it } }
        val result = events.filterIsInstance<CoverageEvent.Completed>().single().result
        val coarse = events.filterIsInstance<CoverageEvent.Tile>().filter { it.level == 2 }.flatMap { it.samples }
        val keys = result.samples.map { it.key }
        assertEquals(keys.size, keys.toSet().size, "no sample computed twice")
        assertTrue(coarse.all { it.key in keys.toSet() }, "coarse samples are kept")
        assertTrue(result.samples.any { it.level < 2 }, "something was refined")
        for (s in result.samples.filter { it.level < 2 }) {
            assertTrue(CellSample.key(s.level + 1, s.bi / 2, s.bj / 2) in keys.toSet(), "child without parent")
        }
        // Every in-radius fine cell is filled; refined cells hold values of their finer sample.
        assertTrue(result.raster.computedCells() > 0)
        val sizes = result.raster.layer(RasterLayer.SAMPLE_SIZE_M).filter { !it.isNaN() }.toSet()
        assertTrue(25f in sizes && 100f in sizes, "$sizes")
    }

    @Test
    fun cancellationStopsPromptly() = runTest(timeout = 120.seconds) {
        val terrain = EngineFixtures.PartialTerrain(xM = 1e9)
        val scene = fx.scene(fx.city(10, 900.0), terrain = terrain)
        val cfg = fx.config(radiusM = 2_000.0, cellM = 25.0).copy(budget = ResourceBudget(chunkSize = 16))
        val sim = CoverageSimulation(scene, cfg)
        withContext(dispatcher) {
            val firstTile = CompletableDeferred<Unit>()
            val job = launch {
                sim.run(dispatcher).collect { if (it is CoverageEvent.Tile) firstTile.complete(Unit) }
            }
            firstTile.await()
            val mark = TimeSource.Monotonic.markNow()
            job.cancelAndJoin()
            val stopMs = mark.elapsedNow().inWholeMilliseconds
            val calls = terrain.calls
            kotlinx.coroutines.delay(300)
            assertTrue(stopMs < 2_000, "stopped after $stopMs ms")
            assertTrue(terrain.calls - calls < 10_000, "work continued: ${terrain.calls - calls} terrain calls")
        }
    }

    @Test
    fun linkOnlyChangesAreReevaluatedWithoutRetracing() = runTest(timeout = 120.seconds) {
        val scene = fx.scene(listOf(fx.box("b", 60.0, -20.0, 80.0, 20.0, 15.0)))
        val cfg = fx.config(radiusM = 150.0, cellM = 25.0)
        val first = withContext(dispatcher) { CoverageSimulation(scene, cfg).compute(dispatcher) }
        val louder = cfg.copy(transmitter = cfg.transmitter.copy(txPowerDbm = 27.0))
        val second = withContext(dispatcher) { CoverageSimulation(scene, louder).compute(dispatcher, first) }
        assertEquals(ChangeImpact.LINK_ONLY, second.stats.impact)
        assertEquals(0, second.stats.retraced)
        val a = first.raster.layer(RasterLayer.MEDIAN_RSSI_DBM)
        val b = second.raster.layer(RasterLayer.MEDIAN_RSSI_DBM)
        for (k in a.indices) if (!a[k].isNaN()) assertEquals(a[k] + 5f, b[k], 1e-3f)
        val higher = cfg.copy(transmitter = cfg.transmitter.copy(heightAglM = 20.0))
        val third = withContext(dispatcher) { CoverageSimulation(scene, higher).compute(dispatcher, first) }
        assertEquals(ChangeImpact.FULL, third.stats.impact)
        assertEquals(third.stats.samples, third.stats.retraced)
    }

    @Test
    fun multiNodeStrongestNodeIsTheNearOne() = runTest(timeout = 120.seconds) {
        val scene = fx.scene(emptyList())
        val base =
            fx.config(radiusM = 700.0, cellM = 50.0).copy(receiver = fx.config().receiver.copy(txPowerDbm = 22.0))
        val a = base.transmitter.copy(id = "A", position = fx.at(-300.0, 0.0))
        val b = base.transmitter.copy(id = "B", position = fx.at(300.0, 0.0))
        val mn =
            MultiNodeCoverage(
                scene,
                base,
                listOf(MeshTransmitter(a, MeshNode("A", MeshRole.ROUTER)), MeshTransmitter(b, MeshNode("B"))),
            )
        val r = withContext(dispatcher) { mn.compute(dispatcher, gatewayId = "A") }
        val g = r.grid
        var checked = 0
        for (j in 0 until g.rows) {
            for (i in 0 until g.cols) {
                val x = fx.frame().toLocal(g.cellCenter(i, j)).x
                val idx = g.index(i, j)
                if (r.cells[idx] == null || kotlin.math.abs(x) < 60) continue
                val near = if (x < 0) 0 else 1
                val median = r.perNode.map { it.raster.layer(RasterLayer.MEDIAN_RSSI_DBM)[idx] }
                if (median.any { it.isNaN() }) continue
                assertEquals(near, r.strongestNode[idx], "cell $i,$j x=$x medians=$median")
                checked++
            }
        }
        assertTrue(checked > 20)
        val links = mn.linkMatrix()
        assertTrue(links.p(0, 1) > 0.99, "600 m flat LOS link")
        assertTrue(r.cells.filterNotNull().all { it.networkDeliveryProbability != null })
    }
}

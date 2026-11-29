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

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.measureTime

/**
 * Throughput on a synthetic 2 km × 2 km scene with 45 × 45 = 2 025 authored buildings (flat terrain). Prints cells/s
 * per mode, single thread (point predictor loop) and parallel (coverage simulation on Dispatchers.Default). Timings are
 * machine-dependent and not asserted.
 */
@Suppress("InjectDispatcher")
class EngineBenchmark {
    private val fx = EngineFixtures
    private val scene = fx.scene(fx.city(45, 1_000.0))

    @Test
    fun cellsPerSecondPerMode() {
        assertTrue(scene.buildings.size >= 2_000)
        val rnd = Random(11)
        val points = List(400) { fx.at(-1_000.0 + 2_000.0 * rnd.nextDouble(), -1_000.0 + 2_000.0 * rnd.nextDouble()) }
        val counts =
            mapOf(SimulationMode.FAST to 400, SimulationMode.BALANCED to 150, SimulationMode.HIGH_ACCURACY to 30)
        for ((mode, n) in counts) {
            val cfg =
                fx.config(radiusM = 1_000.0, mode = mode, cellM = mode.defaultCellM, txHeightM = 30.0)
                    .copy(reflectionOrder = mode.maxReflectionOrder)
            val pp = PointPredictor(scene, cfg)
            pp.predict(points[0]) // warm-up
            val t = measureTime { for (k in 0 until n) pp.predict(points[k]) }
            println(
                "BENCH point ${mode.name}: ${"%.1f".format(
                    n / t.inWholeMicroseconds.toDouble() * 1e6,
                )} cells/s (1 thread, n=$n)",
            )
        }
        val cov = fx.config(radiusM = 600.0, mode = SimulationMode.BALANCED, cellM = 40.0, levels = 1, txHeightM = 30.0)
        var samples = 0
        val t = measureTime {
            samples = runBlocking { CoverageSimulation(scene, cov).compute(Dispatchers.Default).stats.samples }
        }
        val cores = Runtime.getRuntime().availableProcessors()
        println(
            "BENCH coverage BALANCED r=600 m, 40 m, 1 refinement level: $samples samples in $t " +
                "(${"%.1f".format(samples / t.inWholeMicroseconds.toDouble() * 1e6)} cells/s, $cores cores)",
        )
    }
}

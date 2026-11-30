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
package org.meshtastic.core.rfsim.eval

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Timeout
import org.meshtastic.core.rfsim.engine.RasterLayer
import org.meshtastic.core.rfsim.engine.SessionPrediction
import org.meshtastic.core.rfsim.engine.SessionPredictionEvent
import org.meshtastic.core.rfsim.geodata.DatasetResult
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The app's prediction layers ([SessionPrediction], terrain only, no buildings) on each real session separately,
 * exactly as the range-test map computes them: what calibration the app would apply and its held-out accuracy. PENDING
 * when the git-ignored fixtures or the cached terrain are absent.
 */
class AppPredictionEvalTest {
    @Test
    @Timeout(value = 10, unit = TimeUnit.MINUTES)
    fun appPipelineOnRealSessions() = runBlocking {
        val report = StringBuilder("# App prediction layers (terrain only) on the real sessions\n\n")
        val fetcher = GeoFetcher()
        for (name in EvalSessions.CALIBRATION + EvalSessions.YAGI) {
            val s =
                EvalSessions.load(name)
                    ?: run {
                        println("PENDING: fixture $name not in workspace")
                        return@runBlocking
                    }
            val tx = requireNotNull(s.session.transmitter.position)
            val box = EvalSessions.bbox(listOf(s), tx, marginM = 2_000.0)
            val failures = mutableListOf<String>()
            val (terrain, tiles, _) = EvalSceneBuilder.terrain(box, fetcher, failures)
            val loaded =
                terrain as? DatasetResult.Loaded
                    ?: run {
                        println("PENDING: terrain unavailable ($failures)")
                        return@runBlocking
                    }
            val scene = SessionPrediction.scene(tx, loaded.value, loaded.info).scene
            val t0 = System.nanoTime()
            val last = SessionPrediction.run(scene, s.measurements, s.session, Dispatchers.Default, 0L).last()
            val ms = (System.nanoTime() - t0) / 1_000_000
            val r = assertIs<SessionPredictionEvent.Done>(last).result
            val held = r.residuals.mapNotNull { res -> res.heldOutRssiDbm?.let { res.measuredRssiDbm - it } }
            val inSample = r.residuals.map { it.residualDb }
            report.append("## $name\n\n")
            report.append("- terrain tiles $tiles, radius ${r.setup.config.radiusM.toInt()} m, ")
            report.append("cells ${r.coverage.raster.computedCells(RasterLayer.MEDIAN_RSSI_DBM)}, ")
            report.append("samples ${r.coverage.stats.samples}, wall $ms ms\n")
            report.append("- calibration applied: ${r.calibrationApplied} (verdict ${r.verdict}; ")
            report.append("${r.calibrationSkipReason ?: "—"})\n")
            report.append("- residuals n=${r.residuals.size}; in-sample MAE ${f(inSample.map(::abs).average())} ")
            report.append("bias ${f(inSample.average())}; held-out MAE ${f(held.map(::abs).average())} ")
            report.append("bias ${f(held.average())} (n=${held.size})\n")
            r.scores.forEach { report.append("- CV ${it.model}: MAE ${f(it.rssi.maeDb)} n=${it.rssi.n}\n") }
            report.append("- inferred: ${r.setup.inferred}\n- assumptions: ${r.setup.assumptions}\n\n")
            assertTrue(r.coverage.raster.computedCells() > 0)
        }
        File(EvalPaths.OUT).mkdirs()
        File(EvalPaths.OUT, "app_prediction.md").writeText(report.toString())
        println(report)
    }

    private fun f(v: Double) = if (v.isNaN()) "n/a" else "%.2f".format(v)
}

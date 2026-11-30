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
import org.meshtastic.core.rfsim.engine.SessionPrediction
import org.meshtastic.core.rfsim.engine.SessionPredictionEvent
import org.meshtastic.core.rfsim.engine.SimulationMode
import org.meshtastic.core.rfsim.geodata.BuildingHeightEstimator
import org.meshtastic.core.rfsim.geodata.DatasetResult
import org.meshtastic.core.rfsim.geodata.OverpassParser
import org.meshtastic.core.rfsim.model.EnvironmentType
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The app's prediction layers ([SessionPrediction]) on each real session separately, for each app setting (OSM off, OSM
 * bare earth, OSM with parametric building clutter), exactly as the range-test map computes them: the calibration the
 * app would apply and its held-out accuracy. PENDING when the git-ignored fixtures or the cached terrain are absent.
 */
class AppPredictionEvalTest {
    @Test
    @Timeout(value = 14, unit = TimeUnit.MINUTES)
    fun appPipelineOnRealSessions() = runBlocking {
        val report = StringBuilder("# App prediction layers on the real sessions\n\n")
        val fetcher = GeoFetcher()
        val all = (EvalSessions.CALIBRATION + EvalSessions.YAGI).map { EvalSessions.load(it) }
        if (all.any { it == null }) return@runBlocking println("PENDING: fixtures not in workspace")
        val sessions = all.filterNotNull()
        val tx = requireNotNull(sessions.first().session.transmitter.position)
        // One box for every session (the main evaluation's, so the cached Overpass answer is reused).
        val box = EvalSessions.bbox(sessions.filter { it.name in EvalSessions.CALIBRATION }, tx)
        val failures = mutableListOf<String>()
        val (terrain, tiles, _) = EvalSceneBuilder.terrain(box, fetcher, failures)
        val loaded = terrain as? DatasetResult.Loaded ?: return@runBlocking println("PENDING: terrain ($failures)")
        val osmFetch = fetcher.overpass(box) as? Fetched.Ok ?: return@runBlocking println("PENDING: no OSM")
        val osm =
            OverpassParser(BuildingHeightEstimator(EnvironmentType.DENSE_URBAN), osmFetch.entry.retrievedAtMs)
                .parse(osmFetch.bytes.decodeToString())
        val variants =
            listOf(
                Triple("no OSM (DSM terrain)", null, false),
                Triple("OSM bare earth", osm, false),
                Triple("OSM bare earth + parametric buildings", osm, true),
            )
        report.append("terrain tiles $tiles, OSM buildings ${osm.buildings.size}\n\n")
        report.append("| session | app setting | calibration | verdict | held-out MAE | bias | n | wall ms |\n")
        report.append("|---|---|---|---|---|---|---|---|\n")
        for ((label, o, parametric) in variants) {
            val scene = SessionPrediction.scene(tx, loaded.value, loaded.info, o).scene
            for (s in sessions) {
                val t0 = System.nanoTime()
                val last =
                    SessionPrediction.run(
                        scene,
                        s.measurements,
                        s.session,
                        Dispatchers.Default,
                        0L,
                        SimulationMode.FAST,
                        parametric,
                    )
                        .last()
                val ms = (System.nanoTime() - t0) / 1_000_000
                val r = assertIs<SessionPredictionEvent.Done>(last).result
                val held = r.residuals.mapNotNull { res -> res.heldOutRssiDbm?.let { res.measuredRssiDbm - it } }
                report.append("| ${s.name.substringAfter('-')} | $label | ${r.calibrationApplied} | ${r.verdict} | ")
                report.append("${f(held.map(::abs).average())} | ${f(held.average())} | ${held.size} | $ms |\n")
                assertTrue(r.coverage.raster.computedCells() > 0)
            }
        }
        File(EvalPaths.OUT).mkdirs()
        File(EvalPaths.OUT, "app_prediction.md").writeText(report.toString())
        println(report)
    }

    private fun f(v: Double) = if (v.isNaN()) "n/a" else "%.2f".format(v)
}

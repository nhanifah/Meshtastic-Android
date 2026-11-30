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

import org.junit.jupiter.api.Timeout
import org.meshtastic.core.rfsim.calib.CalibratedHybridPredictor
import org.meshtastic.core.rfsim.calib.CalibrationSample
import org.meshtastic.core.rfsim.calib.ComparisonMetric
import org.meshtastic.core.rfsim.calib.ComparisonReport
import org.meshtastic.core.rfsim.calib.FeaturePredictor
import org.meshtastic.core.rfsim.calib.FoldScheme
import org.meshtastic.core.rfsim.calib.KrigingConfig
import org.meshtastic.core.rfsim.calib.ModelComparison
import org.meshtastic.core.rfsim.calib.ModelReport
import org.meshtastic.core.rfsim.engine.CalibrationBridge
import org.meshtastic.core.rfsim.engine.SimulationConfig
import org.meshtastic.core.rfsim.geodata.DatasetResult
import org.meshtastic.core.rfsim.geodata.SceneSnapshot
import org.meshtastic.core.rfsim.model.FlatTerrain
import org.meshtastic.core.rfsim.model.Scene
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Which scene explains the real Jakarta sessions best: the same observations, engine config (BALANCED physics, first-
 * order reflections), folds and bootstrap on
 *
 * * `terrain-dsm`: Mapterhorn GLO-30 surface model, no buildings (what the app does today);
 * * `terrain-bare`: the bare-earth estimate of that DSM, no buildings (pure terrain);
 * * `buildings-flat`: OSM buildings and vegetation on flat ground at the TX ground height (no terrain);
 * * `terrain+buildings`: bare earth plus OSM buildings and vegetation (the full scene);
 * * `fast-clutter-dsm` / `fast-clutter-bare`: FAST physics (delta-Bullington + the P.2108 clutter statistic, no
 *   buildings traced) on the DSM and on the bare earth.
 * * `fast-parametric-rN`: FAST on the bare earth, each terminal's P.2108 clutter height R and street width ws taken
 *   from the OSM buildings within N m (height and plan-area statistics; the buildings are never traced).
 *
 * Each is scored uncalibrated (`:physics`) and calibrated (`:hybrid`, robust terms + kriging) on held-out folds only.
 * Verdicts are block-bootstrap (500 m) paired differences of absolute RSSI error; IMPROVED/WORSE only when the 95 % CI
 * excludes 0. PENDING when the git-ignored fixtures or the geo-cache are absent.
 */
class SceneComparisonTest {
    private val out = StringBuilder()
    private val cache = SampleCache()

    @Test
    @Timeout(value = 14, unit = TimeUnit.MINUTES)
    fun terrainVersusBuildingsVersusBoth() {
        val sessions = EvalSessions.CALIBRATION.mapNotNull { EvalSessions.load(it) }
        if (sessions.size != EvalSessions.CALIBRATION.size) return println("PENDING: fixtures not in workspace")
        val tx = requireNotNull(sessions.first().session.transmitter.position)
        val box = EvalSessions.bbox(sessions, tx)
        val fetcher = GeoFetcher()
        val full = EvalSceneBuilder.build(box, tx, fetcher)
        if (!full.complete) return println("PENDING: degraded geodata ${full.failures}")
        val report = EvalReport()
        val azimuth = Azimuth.resolve(fetcher, tx, sessions, report)
        val obs = sessions.flatMap { it.observations }
        val failures = mutableListOf<String>()
        val dsm = EvalSceneBuilder.terrain(box, fetcher, failures).first as DatasetResult.Loaded
        val fullScene = full.assembled.scene
        val flat = FlatTerrain(EvalConfig.TX_GROUND_M)
        val scenes =
            linkedMapOf(
                "terrain-dsm" to Scene.build(tx, dsm.value, emptyList(), datasets = listOf(dsm.info)),
                "terrain-bare" to Scene.build(tx, fullScene.terrain, emptyList(), datasets = fullScene.datasets),
                "buildings-flat" to
                    Scene.build(
                        tx,
                        flat,
                        fullScene.buildings.map { it.source },
                        fullScene.vegetation.map { it.source },
                        fullScene.datasets,
                    ),
                "terrain+buildings" to fullScene,
            )
        out.append("# Scene comparison: terrain vs buildings vs both\n\n")
        out.append("TX azimuth ${"%.1f".format(azimuth)}°, ${obs.size} observations, flat ground ")
        out.append("${EvalConfig.TX_GROUND_M} m, ${fullScene.buildings.size} buildings.\n\n")
        val samples = scenes.mapValues { (name, scene) ->
            val cfg = EvalConfig.config(tx, azimuth)
            samples(name, scene, cfg, EvalConfig.bridge(scene, cfg), obs)
        }
        if (samples.values.any { it == null }) return println("PENDING: sample time box reached; re-run")
        val common = samples.values.map { s -> s!!.map { it.id }.toSet() }.reduce { a, b -> a intersect b }
        val byScene = samples.mapValues { (_, s) -> s!!.filter { it.id in common }.sortedBy { it.id } }

        // FAST physics with the P.2108 clutter statistic, from each terrain scene's own feature.
        fun fast(scene: String) = byScene.getValue(scene).map { s ->
            val r = s.features.getValue(CalibrationBridge.rssiKey(CalibrationBridge.TERRAIN))
            val i = s.features[CalibrationBridge.sinrKey(CalibrationBridge.TERRAIN)]
            s.copy(physicsRssiDbm = r, physicsSinrDb = i)
        }
        // Parametric buildings: FAST on the bare earth with each terminal's P.2108 clutter height and street width
        // taken
        // from the OSM buildings' height and plan-area statistics (radius 150 m pre-specified; 75/300 m sensitivity).
        val parametric =
            listOf(150.0, 75.0, 300.0).associate { r ->
                val cfg = EvalConfig.config(tx, azimuth).copy(clutterFromBuildings = true, clutterRadiusM = r)
                val bridge =
                    CalibrationBridge(
                        fullScene,
                        cfg,
                        EvalConfig.terms(),
                        primary = CalibrationBridge.TERRAIN,
                        models = listOf(CalibrationBridge.TERRAIN),
                    )
                val got =
                    samples("fast-parametric-r${r.toInt()}", fullScene, cfg, bridge, obs)
                        ?: return println("PENDING: sample time box reached; re-run")
                "fast-parametric-r${r.toInt()}" to got.filter { it.id in common }.sortedBy { it.id }
            }
        val all =
            byScene +
                ("fast-clutter-dsm" to fast("terrain-dsm")) +
                ("fast-clutter-bare" to fast("terrain-bare")) +
                parametric
        out.append(
            "Common samples: ${common.size}, with RSSI ${all.values.first().count { it.measuredRssiDbm != null }}\n\n",
        )
        for (scheme in EvalRunner.schemes(EvalConfig.SEED)) compare(scheme, all)
        File(EvalPaths.OUT).mkdirs()
        File(EvalPaths.OUT, "scene_comparison.md").writeText(out.toString())
        println(out)
    }

    private fun samples(
        name: String,
        scene: Scene,
        cfg: SimulationConfig,
        bridge: CalibrationBridge,
        obs: List<org.meshtastic.core.rfsim.engine.Observation>,
    ): List<CalibrationSample>? {
        val snapshot =
            SceneSnapshot.of(
                cfg.transmitter.position,
                scene.datasets,
                scene.buildings.map { it.source },
                scene.vegetation.map { it.source },
                mapOf("scene" to name, "terrain" to scene.terrain.info.name),
                emptyList(),
                false,
            )
        val t0 = System.nanoTime()
        val state = cache.fill(cache.key(snapshot, cfg, obs), bridge, obs, deadline)
        out.append("- $name: ${state.samples.size} samples, ${state.dropped.size} dropped, ")
        out.append("${(System.nanoTime() - t0) / NS_PER_MS} ms this run\n")
        return state.samples.takeIf { state.samples.size + state.dropped.size == obs.size }
    }

    private fun compare(scheme: FoldScheme, all: Map<String, List<CalibrationSample>>) {
        val terms = EvalConfig.terms()
        val reports = all.map { (name, s) ->
            ModelComparison.run(
                s,
                listOf(
                    FeaturePredictor(
                        "$name:physics",
                        CalibrationBridge.rssiKey(CalibrationBridge.BALANCED),
                        CalibrationBridge.sinrKey(CalibrationBridge.BALANCED),
                    )
                        .takeUnless { name.startsWith("fast-") }
                        ?: FeaturePredictor(
                            "$name:physics",
                            CalibrationBridge.rssiKey(CalibrationBridge.TERRAIN),
                            CalibrationBridge.sinrKey(CalibrationBridge.TERRAIN),
                        ),
                    CalibratedHybridPredictor("$name:hybrid", terms, kriging = KrigingConfig()),
                ),
                scheme,
            )
        }
        reports.drop(1).forEach { assertEquals(reports.first().folds, it.folds, "identical folds") }
        val merged = ComparisonReport(scheme.label, reports.first().folds, reports.flatMap { it.models })
        val samples = all.values.first()
        out.append("\n## ${scheme.label}\n\n| model | n | MAE dB | bias dB | RMSE dB | P90 AE dB | Brier |\n")
        out.append("|---|---|---|---|---|---|---|\n")
        merged.models.sortedBy { it.pooledRssi.maeDb }.forEach { row(it) }
        val best = merged.models.minBy { it.pooledRssi.maeDb }.name
        out.append("\nPaired verdicts (candidate − baseline |error|, 95 % block-bootstrap CI):\n\n")
        out.append("| candidate | baseline | mean Δ dB | CI | outcome |\n|---|---|---|---|---|\n")
        val pairs =
            merged.models.map { it.name }.filter { it != best }.map { best to it } +
                all.keys.map { "$it:hybrid" to "$it:physics" }
        for ((cand, base) in pairs.distinct()) {
            val v =
                ModelComparison.verdict(
                    merged,
                    samples,
                    base,
                    cand,
                    ComparisonMetric.RSSI_ABSOLUTE_ERROR,
                    EvalRunner.BOOTSTRAP_BLOCK_M,
                    seed = EvalConfig.SEED,
                )
            out.append(
                "| $cand | $base | ${f(v.meanDifference)} | [${f(v.ciLower)}, ${f(v.ciUpper)}] | ${v.outcome} |\n",
            )
        }
    }

    private fun row(m: ModelReport) {
        val r = m.pooledRssi
        val brier = m.pooledPdr?.brier?.let { "%.3f".format(it) } ?: "—"
        out.append(
            "| ${m.name} | ${r.n} | ${f(r.maeDb)} | ${f(r.meanBiasDb)} | ${f(r.rmseDb)} | ${f(r.p90AeDb)} | $brier |\n",
        )
    }

    private fun f(v: Double) = "%.2f".format(v)

    private companion object {
        const val NS_PER_MS = 1_000_000L
        const val BUDGET_MIN = 11L
        val deadline = System.nanoTime() + BUDGET_MIN * 60_000_000_000L
    }
}

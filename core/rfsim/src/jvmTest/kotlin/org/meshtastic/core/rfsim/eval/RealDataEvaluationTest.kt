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
import org.meshtastic.core.rfsim.calib.CalibrationSample
import org.meshtastic.core.rfsim.calib.FeatureKeys
import org.meshtastic.core.rfsim.calib.FoldScheme
import org.meshtastic.core.rfsim.calib.SampleScope
import org.meshtastic.core.rfsim.calib.VerdictOutcome
import org.meshtastic.core.rfsim.engine.CalibrationBridge
import org.meshtastic.core.rfsim.engine.IngestObservations
import org.meshtastic.core.rfsim.engine.Observation
import org.meshtastic.core.rfsim.engine.PointPredictor
import org.meshtastic.core.rfsim.engine.SessionRole
import org.meshtastic.core.rfsim.engine.YagiPrior
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.Polygons
import org.meshtastic.core.rfsim.geo.Wgs84
import org.meshtastic.core.rfsim.geodata.OverpassQuery
import org.meshtastic.core.rfsim.prop.P525
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.atan2
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Real-data evaluation of the hybrid model on the user's two buntut-tikus sessions over the real Jakarta geography (OSM
 * via Overpass + Mapterhorn terrain). Fixtures and the geodata cache are git-ignored; the test is PENDING (passes with
 * a message, asserts nothing about physics) when the fixtures are absent or a geodata fetch failed. Results go to
 * `$RFSIM_OUT` (default `~/.rfsim-tools/eval`): `results.md` and two PNG plots. See
 * `core/rfsim/docs/real-data-evaluation.md`.
 *
 * Reproduce: `./gradlew :core:rfsim:jvmTest --tests 'org.meshtastic.core.rfsim.eval.*'` (set RFSIM_OFFLINE=1 to use
 * only the cache, RFSIM_AZ_SWEEP=0 to skip the ±20° azimuth re-runs).
 */
class RealDataEvaluationTest {
    private val out = EvalReport()
    private val cache = SampleCache()

    /** Engine sampling stops here so the whole Gradle test task stays under its 15 min ceiling. */
    private val deadlineNs = System.nanoTime() + SAMPLE_BUDGET_MIN * NS_PER_MIN

    @Test
    @Timeout(value = 14, unit = TimeUnit.MINUTES)
    fun hybridModelOnRealJakartaSessions() {
        val sessions = EvalSessions.CALIBRATION.mapNotNull { EvalSessions.load(it) }
        if (sessions.size != EvalSessions.CALIBRATION.size) {
            println("PENDING: real session fixtures not in workspace")
            return
        }
        val tx = requireNotNull(sessions.first().session.transmitter.position)
        sessions.drop(1).forEach { s ->
            out.line(
                "TX of ${s.name} vs ${sessions.first().name}: " +
                    "${f(Wgs84.inverse(tx, s.session.transmitter.position!!).distanceM)} m apart",
            )
        }
        assertEquals(1, sessions.map { IngestObservations.receiverGroup(it.session) }.toSet().size, "one RX group")
        assertTrue(sessions.all { IngestObservations.classify(it.session) == SessionRole.PROPAGATION })
        describeSessions(sessions)
        val box = EvalSessions.bbox(sessions, tx)
        val fetcher = GeoFetcher()
        val scene = EvalSceneBuilder.build(box, tx, fetcher)
        out.scene(scene)
        out.line(
            "ODbL attribution: ${OverpassQuery.attribution()}; " +
                "terrain: Terrain data © Mapterhorn (mapterhorn.com/attribution)",
        )
        if (!scene.complete) {
            out.line("PENDING: degraded geodata (${scene.failures.joinToString()}); physics assertions skipped")
            write()
            return
        }
        val azimuth = Azimuth.resolve(fetcher, tx, sessions, out)
        txDiagnostics(scene, tx)
        evaluate(scene, tx, sessions, azimuth)
        write()
    }

    private fun evaluate(scene: EvalScene, tx: LatLon, sessions: List<LoadedSession>, azimuthDeg: Double) {
        val obs = sessions.flatMap { it.observations }
        assertEquals(obs.size, obs.map { it.id }.toSet().size, "observation ids unique across sessions")
        val samples = buildSamples(scene, tx, azimuthDeg, obs) ?: return
        assertTrue(samples.isNotEmpty())
        consistency(samples)
        val all = analyse("ALL samples (pre-specified primary analysis)", samples)
        plots(samples, all, "")
        val far = samples.filter { (it.features[FeatureKeys.DISTANCE_M] ?: 0.0) >= NEAR_TX_M }
        val sub = analyse("d ≥ ${NEAR_TX_M.toInt()} m from TX (post-hoc sensitivity analysis)", far)
        plots(far, sub, "_ge500m")
        reflections(scene, tx, azimuthDeg, far)
        write()
        if (System.getenv("RFSIM_AZ_SWEEP") != "0") azimuthSweep(scene, tx, obs, azimuthDeg)
    }

    /**
     * Why BALANCED == buildings beyond 500 m: re-trace a fixed subsample with the severe-terrain-shadow reflection
     * pruning on (default) and off, and count valid first-order reflections.
     */
    private fun reflections(scene: EvalScene, tx: LatLon, azimuthDeg: Double, far: List<CalibrationSample>) {
        val cfg = EvalConfig.config(tx, azimuthDeg)
        val pick = far.filter { it.measuredRssiDbm != null }.sortedBy { it.id }.filterIndexed { i, _ -> i % 12 == 0 }
        val noPrune = cfg.budget.copy(pruneReflectionsInSevereTerrainShadow = false)
        val on = PointPredictor(scene.assembled.scene, cfg)
        val off = PointPredictor(scene.assembled.scene, cfg.copy(budget = noPrune))
        val t0 = System.nanoTime()
        val a = pick.parallelStream().map { on.physics(it.position) }.toList()
        val b = pick.parallelStream().map { off.physics(it.position) }.toList()
        val gain = b.zip(a).mapNotNull { (x, y) -> if (x != null && y != null) x.pathGainDb - y.pathGainDb else null }
        val median = gain.sorted().let { it.getOrElse(it.size / 2) { Double.NaN } }
        out.line(
            "reflections (≥500 m, ${pick.size} received samples): pruning on → " +
                "${a.count { (it?.validReflections ?: 0) > 0 }} with a valid reflection " +
                "(${a.count { it?.reflectionsPruned == true }} pruned); pruning off → " +
                "${b.count { (it?.validReflections ?: 0) > 0 }} with a valid reflection, " +
                "median gain change ${f(median)} dB, max ${f(gain.maxOrNull() ?: Double.NaN)} dB " +
                "(${(System.nanoTime() - t0) / NS_PER_MS} ms)",
        )
    }

    /** Every fold scheme on [samples], tables, verdicts, full fit; returns the 500 m spatial-block result. */
    private fun analyse(label: String, samples: List<CalibrationSample>): SchemeResult {
        out.line("# $label: ${samples.size} samples, ${samples.count { it.measuredRssiDbm != null }} with RSSI")
        val terms = EvalConfig.terms()
        val results = EvalRunner.schemes(EvalConfig.SEED).map { EvalRunner.run(samples, terms, it, EvalConfig.SEED) }
        results.forEach { out.line("CV ${it.scheme.label}: ${it.wallMs} ms (${it.report.folds.size} folds)") }
        out.rssi(results)
        out.pdr(results)
        results.forEach { out.reliability(it, listOf(CalibrationBridge.BALANCED, EvalRunner.HYBRID)) }
        results.forEach { out.verdicts(it) }
        out.fit(EvalRunner.fullFit(samples, terms))
        for (r in results) {
            val primary = r.verdicts.first { it.baseline == CalibrationBridge.BALANCED }
            out.line(
                "${r.scheme.label}: improvement over balanced physics claimed = " +
                    "${primary.outcome == VerdictOutcome.IMPROVED} (${primary.outcome})",
            )
            r.report.models.forEach { assertTrue(it.pooledRssi.n == 0 || it.pooledRssi.maeDb.isFinite(), it.name) }
        }
        val cv500 = results.first { it.scheme is FoldScheme.SpatialBlock && it.scheme.blockSizeM == 500.0 }
        out.strata(cv500, samples, STRATA_M)
        return cv500
    }

    /**
     * Data-consistency diagnostic (reported, never used to filter): received RSSI above a generous line-of-sight
     * free-space bound — Pt + (Yagi prior + 1σ) + (whip + 1σ) − FSPL(horizontal distance), no body loss — cannot come
     * from the stated geometry, so those positions/heights are not what the model assumes.
     */
    private fun consistency(samples: List<CalibrationSample>) {
        val maxGain =
            YagiPrior.GAIN_DBI + YagiPrior.GAIN_SIGMA_DB + EvalConfig.RX_WHIP_GAIN_DBI + EvalConfig.RX_GAIN_SIGMA_DB
        val rssi = samples.filter { it.measuredRssiDbm != null }
        val above = rssi.filter { s ->
            val d = maxOf(s.features[FeatureKeys.DISTANCE_M] ?: return@filter false, 1.0)
            s.measuredRssiDbm!! > EvalConfig.TX_POWER_DBM + maxGain - P525.fsplDb(d, EvalConfig.F_MHZ)
        }
        val near = above.count { (it.features[FeatureKeys.DISTANCE_M] ?: 0.0) < NEAR_TX_M }
        out.line(
            "consistency: ${above.size}/${rssi.size} received samples exceed the LOS free-space bound " +
                "($near of them < ${NEAR_TX_M.toInt()} m from TX); " +
                "${rssi.count { (it.features[FeatureKeys.DISTANCE_M] ?: 0.0) < NEAR_TX_M }} received samples are < " +
                "${NEAR_TX_M.toInt()} m from TX",
        )
    }

    /** Cached engine samples + the P.1812 feature, or null (PENDING) when the time box ran out first. */
    private fun buildSamples(
        scene: EvalScene,
        tx: LatLon,
        azimuthDeg: Double,
        obs: List<Observation>,
    ): List<CalibrationSample>? {
        val cfg = EvalConfig.config(tx, azimuthDeg)
        val bridge = EvalConfig.bridge(scene.assembled.scene, cfg)
        val key = cache.key(scene.assembled.snapshot, cfg, obs)
        val state = cache.fill(key, bridge, obs, deadlineNs)
        val done = state.samples.size + state.dropped.size
        out.line(
            "## Timing (azimuth ${f(azimuthDeg, 1)}°)\nscene build ${scene.buildMs} ms; " +
                "engine samples $done/${obs.size} " +
                "(${state.dropped.size} outside DEM), " +
                "${f(state.computeWallMs.toDouble() / maxOf(done, 1), 1)} ms wall " +
                "per observation on ${Runtime.getRuntime().availableProcessors()} threads " +
                "(${f(state.computeWallMs / MS_PER_MIN, 1)} min total; 3 engine variants + FSPL per observation)",
        )
        if (done < obs.size) {
            out.line("PENDING: time box reached with $done/${obs.size} samples cached; re-run to continue")
            return null
        }
        val t0 = System.nanoTime()
        val txGround = scene.assembled.scene.terrain.elevationM(tx) ?: Double.NaN
        val p1812 = AppP1812Baseline(PointPredictor(scene.assembled.scene, cfg), txGround)
        val samples = state.samples.parallelStream().map { p1812.augment(it) }.toList()
        out.line(
            "P.1812 feature on ${samples.count { AppP1812Baseline.RSSI in it.features }}/${samples.size} samples " +
                "in ${(System.nanoTime() - t0) / NS_PER_MS} ms",
        )
        return samples
    }

    /** ±20° Yagi azimuth: full re-trace, spatial-block 500 m CV of the physics variants and the hybrid. */
    private fun azimuthSweep(scene: EvalScene, tx: LatLon, obs: List<Observation>, az0: Double) {
        out.line("## Azimuth sensitivity (spatial-block 500 m)")
        out.line("| azimuth | set | predictor | n | MAE | bias | RMSE |")
        out.line("|---|---|---|---|---|---|---|")
        for (d in listOf(-AZ_STEP_DEG, AZ_STEP_DEG)) {
            val az = (az0 + d + FULL_TURN) % FULL_TURN
            val samples = buildSamples(scene, tx, az, obs) ?: continue
            val scheme = FoldScheme.SpatialBlock(500.0, 5, EvalConfig.SEED)
            val far = samples.filter { (it.features[FeatureKeys.DISTANCE_M] ?: 0.0) >= NEAR_TX_M }
            for ((set, ss) in listOf("all" to samples, "≥500 m" to far)) {
                val r = EvalRunner.run(ss, EvalConfig.terms(), scheme, EvalConfig.SEED)
                for (name in SWEEP_MODELS) {
                    val m = r.report.model(name).pooledRssi
                    out.line(
                        "| ${f(az, 1)} (${d.toInt()}°) | $set | $name | ${m.n} | ${f(m.maeDb)} | " +
                            "${f(m.meanBiasDb)} | " +
                            "${f(m.rmseDb)} |",
                    )
                }
            }
        }
    }

    private fun plots(samples: List<CalibrationSample>, r: SchemeResult, suffix: String) {
        val byId = samples.associateBy { it.id }
        fun series(
            name: String,
            color: java.awt.Color,
            x: (CalibrationSample, Double) -> Double,
            y: (CalibrationSample, Double) -> Double,
        ): Series {
            val held =
                r.report.model(name).predictions.mapNotNull { h ->
                    val s = byId.getValue(h.sampleId)
                    val p = h.prediction.rssiDbm
                    if (s.scope == SampleScope.DIRECT_LINK && s.measuredRssiDbm != null && p != null) s to p else null
                }
            return Series(
                name,
                color,
                held.map { (s, p) -> x(s, p) }.toDoubleArray(),
                held.map { (s, p) -> y(s, p) }.toDoubleArray(),
            )
        }
        val dist = { s: CalibrationSample, _: Double -> (s.features["distanceM"] ?: Double.NaN) / 1000 }
        val res = { s: CalibrationSample, p: Double -> s.measuredRssiDbm!! - p }
        val names =
            listOf(
                CalibrationBridge.BALANCED to java.awt.Color(0, 90, 200),
                EvalRunner.HYBRID to java.awt.Color(220, 80, 0),
            )
        EvalPlots.scatter(
            File(EvalPaths.OUT, "pred_vs_measured$suffix.png"),
            "Held-out RSSI, ${r.scheme.label} $suffix",
            "predicted RSSI (dBm)",
            "measured RSSI (dBm)",
            names.map { (n, c) -> series(n, c, { _, p -> p }, { s, _ -> s.measuredRssiDbm!! }) },
            identity = true,
        )
        EvalPlots.scatter(
            File(EvalPaths.OUT, "residual_vs_distance$suffix.png"),
            "Held-out residual (measured − predicted), ${r.scheme.label} $suffix",
            "TX–RX distance (km)",
            "residual (dB)",
            names.map { (n, c) -> series(n, c, dist, res) },
            identity = false,
        )
    }

    private fun describeSessions(sessions: List<LoadedSession>) {
        out.line("## Sessions")
        for (s in sessions + listOfNotNull(EvalSessions.load(EvalSessions.YAGI))) {
            val o = s.observations
            val rec = o.count { it.received == true }
            val miss = o.count { it.received == false }
            val rssi = o.mapNotNull { it.measuredRssiDbm }.sorted()
            val role = IngestObservations.classify(s.session)
            out.line(
                "${s.name}: role $role, observations ${o.size} (received $rec, missed $miss), " +
                    "QC-rejected ${s.measurements.count { it.qcRejected }}, Σweight ${f(o.sumOf { it.weight }, 1)}, " +
                    "RSSI median ${rssi.getOrNull(rssi.size / 2)} dBm, " +
                    "range ${rssi.firstOrNull()}…${rssi.lastOrNull()}, " +
                    "observed PDR ${f(rec.toDouble() / (rec + miss), 3)}" +
                    if (role == SessionRole.POINTING_EXPERIMENT) " — EXCLUDED" else "",
            )
        }
    }

    private fun txDiagnostics(scene: EvalScene, tx: LatLon) {
        val s = scene.assembled.scene
        val ground = s.terrain.elevationM(tx)
        val local = s.frame.toLocal(tx)
        val host =
            s.buildings.filter { Polygons.contains(it.ring, org.meshtastic.core.rfsim.geo.Vec2(local.x, local.y)) }
        out.line(
            "TX: DEM ${ground?.let { f(it, 1) }} m (EGM2008), antenna ${EvalConfig.TX_HEIGHT_AGL_M} m above it; " +
                "OSM footprints containing TX: " +
                host.joinToString {
                    "${it.source.id} h=${f(it.source.heightM, 1)} m (${it.source.heightSource}) " +
                        "roof ${f(it.roofM, 1)} m"
                },
        )
    }

    private fun write() {
        File(EvalPaths.OUT).mkdirs()
        File(EvalPaths.OUT, "results.md").writeText(out.text())
    }

    private fun f(v: Double, d: Int = 2) = EvalReport.f(v, d)

    private companion object {
        const val AZ_STEP_DEG = 20.0
        const val NEAR_TX_M = 500.0
        val STRATA_M = listOf(0.0, 200.0, 500.0, 1_000.0, 2_000.0, 3_000.0, 5_000.0)
        const val FULL_TURN = 360.0
        const val SAMPLE_BUDGET_MIN = 9L
        const val NS_PER_MIN = 60_000_000_000L
        const val NS_PER_MS = 1_000_000L
        const val MS_PER_MIN = 60_000.0
        val SWEEP_MODELS =
            listOf(CalibrationBridge.FSPL, CalibrationBridge.BUILDINGS, CalibrationBridge.BALANCED, EvalRunner.HYBRID)
    }
}

/** Yagi azimuth "toward Kemanggisan": Nominatim first result + the RSSI-weighted centroid sanity check (aggregate). */
internal object Azimuth {
    const val QUERY = "Kemanggisan, Jakarta Barat"

    fun resolve(fetcher: GeoFetcher, tx: LatLon, sessions: List<LoadedSession>, out: EvalReport): Double {
        out.line("## Yagi azimuth")
        val received = sessions.flatMap { it.observations }.filter { it.measuredRssiDbm != null }
        val frame = org.meshtastic.core.rfsim.geo.LocalFrame(tx)
        fun bearing(w: (Double) -> Double): Double {
            var x = 0.0
            var y = 0.0
            var sw = 0.0
            for (o in received) {
                val v = frame.toLocal(o.position)
                val wi = w(o.measuredRssiDbm!!)
                x += wi * v.x
                y += wi * v.y
                sw += wi
            }
            return (Math.toDegrees(atan2(x / sw, y / sw)) + 360) % 360
        }
        out.line(
            "bearing TX→centroid of received points: " +
                "RSSI-weighted (mW) ${EvalReport.f(bearing { 10.0.pow(it / 10) }, 1)}°, " +
                "dB above −130 dBm ${EvalReport.f(bearing { it + 130 }, 1)}°, " +
                "unweighted ${EvalReport.f(bearing { 1.0 }, 1)}° " +
                "(n=${received.size})",
        )
        val fetched = fetcher.nominatim(QUERY)
        val place = (fetched as? Fetched.Ok)?.let { NominatimPlace.first(it.bytes.decodeToString()) }
        if (place == null) {
            val fallback = bearing { 10.0.pow(it / 10) }
            out.line(
                "Nominatim unavailable (${(fetched as? Fetched.Failed)?.reason}); " +
                    "azimuth parameter = centroid bearing ${EvalReport.f(fallback, 1)}°",
            )
            return fallback
        }
        val inv = Wgs84.inverse(tx, place.position)
        out.line(
            "Nominatim ${GeoFetcher.nominatimUrl(QUERY)} retrieved " +
                "${java.time.Instant.ofEpochMilli((fetched as Fetched.Ok).entry.retrievedAtMs)}: " +
                "${place.osmType} ${place.osmId} (${place.category}/${place.type}) \"${place.displayName}\" at " +
                "${place.position.latitude}, ${place.position.longitude} → " +
                "azimuth ${EvalReport.f(inv.initialBearingDeg, 2)}°, ${EvalReport.f(inv.distanceM, 0)} m",
        )
        return inv.initialBearingDeg
    }
}

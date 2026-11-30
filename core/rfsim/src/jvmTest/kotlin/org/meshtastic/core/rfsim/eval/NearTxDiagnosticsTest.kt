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

import org.meshtastic.core.rfsim.antenna.AntennaPattern
import org.meshtastic.core.rfsim.engine.LinkTracer
import org.meshtastic.core.rfsim.engine.Observation
import org.meshtastic.core.rfsim.engine.SimulationMode
import org.meshtastic.core.rfsim.engine.TerrainVisibility
import org.meshtastic.core.rfsim.engine.TracedLink
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.RayPoint
import org.meshtastic.core.rfsim.geo.Wgs84
import org.meshtastic.core.rfsim.model.Scene
import org.meshtastic.core.rfsim.multipath.Facades
import org.meshtastic.core.rfsim.multipath.ImageSourceReflector
import org.meshtastic.core.rfsim.multipath.LinkEndpoint
import org.meshtastic.core.rfsim.multipath.ReflectorConfig
import org.meshtastic.core.rfsim.prop.DeltaBullingtonResult
import org.meshtastic.core.rfsim.prop.P525
import java.io.File
import kotlin.test.Test

/**
 * Term-by-term dump of the engine on received packets near the transmitter (< 500 m), to find why BALANCED predicts
 * 60–120 dB below the measurements there. Gated by `RFSIM_DIAG=1` (it re-traces every near-TX observation); writes
 * `near_tx_diagnostics.md` into `$RFSIM_OUT`. Only distances, bearings and heights are printed, never positions.
 */
class NearTxDiagnosticsTest {
    private val out = StringBuilder()

    @Test
    fun dumpNearTransmitterTerms() {
        if (System.getenv("RFSIM_DIAG") != "1") {
            println("SKIPPED: set RFSIM_DIAG=1")
            return
        }
        val sessions = EvalSessions.CALIBRATION.mapNotNull { EvalSessions.load(it) }
        if (sessions.size != EvalSessions.CALIBRATION.size) return println("PENDING: no fixtures")
        val tx = requireNotNull(sessions.first().session.transmitter.position)
        val scene = EvalSceneBuilder.build(EvalSessions.bbox(sessions, tx), tx, GeoFetcher())
        if (!scene.complete) return println("PENDING: degraded geodata")
        val s = scene.assembled.scene
        val cfg = EvalConfig.config(tx, AZIMUTH_DEG).copy(reflectionOrder = 0)
        val buildings = LinkTracer(s, cfg)
        val fast = LinkTracer(s, cfg.copy(mode = SimulationMode.FAST))
        val obs = sessions.flatMap { it.observations }.filter { it.measuredRssiDbm != null }
        val near = obs.map { it to Wgs84.inverse(tx, it.position).distanceM }.filter { it.second < NEAR_M }
        line("# Near-TX diagnostics (${near.size} received packets < ${NEAR_M.toInt()} m)")
        line("scene warnings: ${s.warnings.joinToString { it.code }}; terrain ${s.terrain.info.name}")
        aggregate(near, buildings, fast)
        val picks = near.sortedBy { it.second }.let { l -> (0 until PICKS).map { l[it * (l.size - 1) / (PICKS - 1)] } }
        for ((o, d) in picks) detail(s, tx, o, d, buildings)
        val far = obs.filter { Wgs84.inverse(tx, it.position).distanceM >= NEAR_M }.sortedBy { it.id }
        reflectionCandidates(
            s,
            far.filterIndexed { i, _ -> i % FAR_STRIDE == 0 },
            LinkTracer(s, cfg.copy(reflectionOrder = 1)),
        )
        File(EvalPaths.OUT).mkdirs()
        File(EvalPaths.OUT, "near_tx_diagnostics.md").writeText(out.toString())
        println(out)
    }

    private fun aggregate(near: List<Pair<Observation, Double>>, b: LinkTracer, fast: LinkTracer) {
        val rows =
            near.parallelStream().map { (o, d) -> Triple(o, d, b.trace(o.position) to fast.trace(o.position)) }.toList()
        val byType = HashMap<String, MutableList<Double>>()
        var rxIndoor = 0
        val excess = ArrayList<Double>()
        for ((_, _, pair) in rows) {
            val link = pair.first ?: continue
            val dir = link.direct
            if (dir.geometry.rxIndoor) rxIndoor++
            val fspl = P525.fsplDb(dir.geometry.distance3dM, EvalConfig.F_MHZ)
            val lossOverFspl = -(link.aggregate.totalPowerDbm) - fspl + dir.dominant.txGainDbi + dir.dominant.rxGainDbi
            excess += lossOverFspl
            byType.getOrPut("${dir.dominant.type}${if (dir.geometry.rxIndoor) "/rxIndoor" else ""}") { ArrayList() } +=
                lossOverFspl
        }
        excess.sort()
        line("excess loss of the BALANCED aggregate over FSPL (gains removed), dB: n=${excess.size}")
        line("  quantiles 10/50/90/max: ${q(excess, 0.1)} / ${q(excess, 0.5)} / ${q(excess, 0.9)} / ${q(excess, 1.0)}")
        line("  RX inside an OSM footprint (P.2109 entry applied): $rxIndoor")
        for ((k, v) in byType.entries.sortedBy { it.key }) {
            v.sort()
            line("  dominant $k: n=${v.size}, median ${q(v, 0.5)}, P90 ${q(v, 0.9)}")
        }
    }

    private fun detail(s: Scene, tx: LatLon, o: Observation, d: Double, tracer: LinkTracer) {
        val link = tracer.trace(o.position) ?: return
        val dir = link.direct
        val g = dir.geometry
        val l = dir.losses
        val fspl = P525.fsplDb(g.distance3dM, EvalConfig.F_MHZ)
        val conducted = EvalConfig.TX_POWER_DBM - 6.0
        line("\n## d = ${f(d, 0)} m, bearing ${f(Wgs84.inverse(tx, o.position).initialBearingDeg, 1)}°")
        line(
            "measured ${o.measuredRssiDbm} dBm; BALANCED(no refl) ${f(
                conducted + link.aggregate.totalPowerDbm,
            )} dBm; " +
                "FSPL-only ${f(conducted + dir.dominant.txGainDbi + dir.dominant.rxGainDbi - fspl)} dBm",
        )
        line(
            "geometry: d3d ${f(g.distance3dM, 1)} m, elevation ${f(g.elevationAngleDeg, 1)}°, " +
                "txGround ${f(g.txTerrainM, 1)} txAnt ${f(g.txAntennaM, 1)}, rxGround ${f(g.rxTerrainM, 1)} " +
                "rxAnt ${f(g.rxAntennaM, 1)}, txIndoor ${g.txIndoor}, rxIndoor ${g.rxIndoor}",
        )
        line(
            "losses: FSPL ${f(fspl)}; terrain DB ${bull(l.terrainDiffraction)}; surface DB " +
                "${l.surfaceDiffraction?.let { bull(it) }}; veg depth ${f(l.vegetationDepthM, 1)} m → " +
                "${f(l.vegetationDb)} dB; entry tx ${l.txBuildingEntry?.medianDb?.let { f(it) }} " +
                "rx ${l.rxBuildingEntry?.medianDb?.let { f(it) }}",
        )
        l.penetration?.let { p ->
            line(
                "penetration: ${p.buildingCount} bldgs, ${p.wallCount} walls, indoor ${f(p.indoorLengthM, 1)} m, " +
                    "mean ${f(p.statistics.meanDb)} dB (σ ${f(p.statistics.sigmaDb)})",
            )
        }
        l.cornerDiffraction?.let { line("corner: v ${f(it.v)} loss ${f(it.lossDb)} dB, length ${f(it.lengthM, 1)} m") }
        for (p in dir.paths) {
            line(
                "  path ${p.type}: Gt ${f(p.txGainDbi)} (dep el ${f(p.departureElevationDeg, 1)}°) " +
                    "Gr ${f(p.rxGainDbi)} (arr el ${f(p.arrivalElevationDeg, 1)}°) " +
                    "FSPL ${f(p.freeSpaceLossDb)} diff ${f(p.diffractionLossDb)} pen ${f(p.penetrationLossDb)} " +
                    "veg ${f(p.vegetationLossDb)} → ${f(p.receivedPowerDbm)} dB",
            )
        }
        line("  dominant ${dir.dominant.type}; ${dir.warnings.joinToString()}")
        profile(link)
    }

    /**
     * Facade-candidate audit on far links: walls in the 500 m excess ellipse; walls with a specular point (both
     * terminals outside, image point on the wall); how many of those were inside the old cap (200 nearest to the direct
     * line); valid (visible) reflections under the old cap and under the new pre-filtered cap.
     */
    private fun reflectionCandidates(s: Scene, far: List<Observation>, tracer: LinkTracer) {
        val budget = tracer.config.budget
        val reflector =
            ImageSourceReflector(
                s,
                TerrainVisibility(s, tracer.config.kFactor)::clear,
                ReflectorConfig(maxExcessPathM = budget.maxExcessPathM, maxFacades = budget.maxReflectionFacades),
            )
        val rows =
            far.parallelStream()
                .map { o ->
                    val link = tracer.trace(o.position) ?: return@map null
                    val g = link.direct.geometry
                    val a = RayPoint(s.frame.toLocal(tracer.config.transmitter.position).xy, g.txAntennaM)
                    val b = RayPoint(s.frame.toLocal(o.position).xy, g.rxAntennaM)
                    val all = Facades.inEllipse(s, a.xy, b.xy, budget.maxExcessPathM, Int.MAX_VALUE).map { it.first }
                    val oldCap = all.take(budget.maxReflectionFacades)
                    val txEnd = LinkEndpoint(a, AntennaPattern.ISOTROPIC)
                    val rxEnd = LinkEndpoint(b, AntennaPattern.ISOTROPIC)
                    val fHz = EvalConfig.F_MHZ * 1e6
                    intArrayOf(
                        all.size,
                        reflector.firstOrderGeometries(all, a, b).size,
                        reflector.firstOrderGeometries(oldCap, a, b).size,
                        oldCap.count { reflector.traceChain(listOf(it), txEnd, rxEnd, fHz, 0.0) != null },
                        link.specular.size,
                    )
                }
                .toList()
                .filterNotNull()
        fun med(k: Int) = rows.map { it[k] }.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
        line(
            "\n## Reflection candidates on ${rows.size} far links (every ${FAR_STRIDE}th received ≥ ${NEAR_M.toInt()} m)",
        )
        line(
            "median walls in ellipse ${med(
                0,
            )}, with a specular point ${med(1)}, of which inside the old cap ${med(2)}; " +
                "links with ≥ 1 valid reflection: old cap ${rows.count { it[3] > 0 }}, new ${rows.count { it[4] > 0 }}",
        )
    }

    /** The surface profile around both terminals: where buildings stand and how high the ray is above them. */
    private fun profile(link: TracedLink) {
        val p = link.direct.profile
        val n = p.size
        line("  profile: $n samples, length ${f(p.lengthM, 1)} m, ${p.buildings.size} buildings on the path")
        val worst = (1 until n - 1).sortedByDescending { p.surfaceM[it] - p.losHeightM(it) }.take(WORST)
        for (i in worst.sorted()) {
            val bi = p.buildingIndex[i]
            val b = if (bi >= 0) p.buildings[bi] else null
            line(
                "    at ${f(p.distanceM[i], 1)} m: terrain ${f(p.terrainM[i], 1)} surface ${f(p.surfaceM[i], 1)} " +
                    "ray ${f(p.losHeightM(i), 1)} (Δ ${f(p.surfaceM[i] - p.losHeightM(i), 1)} m, F1 " +
                    "${f(p.fresnelRadiusM(i), 2)} m)" +
                    (
                        b?.let {
                            " bldg ${it.source.id} h ${f(it.source.heightM, 1)} (${it.source.heightSource}) " +
                                "ground ${f(it.groundM, 1)}"
                        } ?: ""
                        ),
            )
        }
    }

    private fun bull(r: DeltaBullingtonResult) =
        "L ${f(r.lossDb)} (actual ${f(r.actual.lossDb)}, v ${f(r.actual.v)}, los ${r.actual.lineOfSight}, " +
            "edges ${r.actual.txEdgeIndex}/${r.actual.rxEdgeIndex} at ${f(r.actual.breakpointM, 1)} m, " +
            "stim ${f(r.actual.txSlope, 3)} srim ${f(r.actual.rxSlope, 3)}; sph ${f(r.sphericalEarthDb)} " +
            "smooth ${f(r.smoothBullingtonDb)} heff ${f(r.effectiveTxHeightM, 1)}/${f(r.effectiveRxHeightM, 1)})"

    private fun q(v: List<Double>, p: Double) = if (v.isEmpty()) "–" else f(v[((v.size - 1) * p).toInt()])

    private fun line(s: String) {
        out.append(s).append('\n')
    }

    private fun f(v: Double, d: Int = 2) = EvalReport.f(v, d)

    private companion object {
        const val NEAR_M = 500.0
        const val PICKS = 10
        const val WORST = 6
        const val FAR_STRIDE = 12

        /** Nominatim "Kemanggisan" azimuth of the evaluation (docs/real-data-evaluation.md). */
        const val AZIMUTH_DEG = 304.85
    }
}

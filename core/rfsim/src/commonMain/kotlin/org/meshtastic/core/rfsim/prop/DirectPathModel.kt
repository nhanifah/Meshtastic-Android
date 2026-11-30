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

package org.meshtastic.core.rfsim.prop

import org.meshtastic.core.rfsim.geo.Bounds2
import org.meshtastic.core.rfsim.geo.BuildingCrossing
import org.meshtastic.core.rfsim.geo.Polygons
import org.meshtastic.core.rfsim.geo.RayPoint
import org.meshtastic.core.rfsim.geo.SceneRay
import org.meshtastic.core.rfsim.geo.Vec2
import org.meshtastic.core.rfsim.geo.Wgs84
import org.meshtastic.core.rfsim.geo.normalizeDeg
import org.meshtastic.core.rfsim.model.LocalBuilding
import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.core.rfsim.model.PropagationPath
import org.meshtastic.core.rfsim.model.RadiationPattern
import org.meshtastic.core.rfsim.model.Scene
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Direct transmitter→receiver physics over the scene's terrain and buildings: P.525 free space, the terrain + building
 * surface profile with exact building edges, Fresnel clearance along the whole path, P.526 delta-Bullington over that
 * profile (over-rooftop diffraction comes out of it), lateral corner diffraction, P.2040 wall penetration with material
 * uncertainty, P.2109 building entry for indoor terminals, and P.833 vegetation. Rooftop diffraction, corner
 * diffraction and penetration are separate ALTERNATIVE paths, never summed. One instance per scene; it holds no
 * per-call state, so it may be shared across threads (the R-trees are immutable).
 */
class DirectPathModel(val scene: Scene, val config: DirectPathConfig = DirectPathConfig()) {
    private val builder = ProfileBuilder(scene, config.sampling)
    private val corners = CornerDiffraction(scene, config.kFactor)
    private val walls = WallPenetration(config.penetration)
    private val diffraction = DiffractionConfig(config.kFactor, config.vertical, config.seaFraction)

    /**
     * Analyzes the path. Patterns take world ENU directions at their own antenna. [txPowerDbm] is the conducted TX
     * power; with the default 0 dBm, each path's receivedPowerDbm is its gain-inclusive negative path loss.
     *
     * @throws IllegalArgumentException when the terrain has no elevation at an endpoint.
     */
    fun analyze(
        tx: Endpoint,
        rx: Endpoint,
        frequencyMHz: Double,
        txPattern: RadiationPattern,
        rxPattern: RadiationPattern,
        txPowerDbm: Double = 0.0,
    ): DirectPathResult = requireNotNull(analyzeOrNull(tx, rx, frequencyMHz, txPattern, rxPattern, txPowerDbm)) {
        "terrain has no elevation at an endpoint"
    }

    /** As [analyze], but null when the DEM has no data at either endpoint (e.g. a grid cell outside coverage). */
    fun analyzeOrNull(
        tx: Endpoint,
        rx: Endpoint,
        frequencyMHz: Double,
        txPattern: RadiationPattern,
        rxPattern: RadiationPattern,
        txPowerDbm: Double = 0.0,
    ): DirectPathResult? {
        val gTx = scene.groundM(tx.position)
        val gRx = scene.groundM(rx.position)
        if (gTx == null || gRx == null) return null
        val inv = Wgs84.inverse(tx.position, rx.position)
        val length = inv.distanceM.coerceAtLeast(MIN_LENGTH_M)
        val a = RayPoint(scene.frame.toLocal(tx.position).xy, gTx + tx.heightAglM)
        val b = RayPoint(scene.frame.toLocal(rx.position).xy, gRx + rx.heightAglM)
        val txHost = if (config.fastMode) null else hostBuilding(a)
        val rxFootprint = if (config.fastMode) null else hostBuilding(b)
        val rxHost = rxFootprint?.takeIf { config.rxPlacement == TerminalPlacement.AUTO }
        val hosts = setOfNotNull(txHost, rxFootprint)
        val dh = b.heightM - a.heightM
        val curvature = if (config.kFactor.isFinite()) length / (2 * config.kFactor * Wgs84.MEAN_RADIUS_M) else 0.0
        val elevationDeg = (atan(dh / length) - curvature) * 180.0 / PI
        val geometry =
            PathGeometry(
                length,
                inv.initialBearingDeg,
                normalizeDeg(inv.finalBearingDeg + 180.0),
                elevationDeg,
                sqrt(length * length + dh * dh),
                gTx,
                gRx,
                a.heightM,
                b.heightM,
                txHost != null,
                rxHost != null,
            )
        val fGHz = frequencyMHz / 1000.0
        val entryTx = txHost?.let { P2109.quantiles(fGHz, abs(elevationDeg), config.buildingEntryType) }
        val entryRx = rxHost?.let { P2109.quantiles(fGHz, abs(elevationDeg), config.buildingEntryType) }
        val ctx =
            PathContext(
                frequencyMHz,
                geometry,
                a,
                b,
                txPattern,
                rxPattern,
                txPowerDbm,
                curvature,
                (entryTx?.medianDb ?: 0.0) + (entryRx?.medianDb ?: 0.0),
            )
        val ends = ProfileEnds(tx.position, rx.position, a.xy, b.xy, gTx, gRx, length)
        val profile =
            builder.build(
                ends,
                a.heightM,
                b.heightM,
                hosts,
                !config.fastMode,
                config.kFactor,
                P525.wavelengthM(frequencyMHz),
            )
        val notes =
            listOfNotNull(
                rxFootprint
                    ?.takeIf { rxHost == null }
                    ?.let {
                        "receiver declared outdoor but its fix is inside ${it.source.id}: " +
                            "footprint excluded as position error"
                    },
            )
        val partial = Partial(ctx, profile, hosts, entryTx, entryRx, notes)
        return if (config.fastMode) fast(partial, tx, rx) else full(partial)
    }

    /** Intermediate state shared by the full and fast evaluations. */
    private data class Partial(
        val ctx: PathContext,
        val profile: SurfaceProfile,
        val hosts: Set<LocalBuilding>,
        val entryTx: BuildingEntryLoss?,
        val entryRx: BuildingEntryLoss?,
        val notes: List<String>,
    )

    private fun full(p: Partial): DirectPathResult {
        val ctx = p.ctx
        val prof = p.profile
        val f = ctx.frequencyMHz
        val surface = deltaBullington(prof, prof.surfaceM, ctx)
        val crossings = SceneRay.crossings(scene, ctx.a, ctx.b, config.kFactor).filter { it.building !in p.hosts }
        val terrain = if (crossings.isEmpty()) surface else deltaBullington(prof, prof.terrainM, ctx)
        val vegDepth = VegetationRay.depthM(scene, ctx.a, ctx.b, config.kFactor)
        val am = config.vegetationMaxAttenuationDb ?: P833.maxAttenuationDb(f)
        val vegDb = P833.lossDb(vegDepth, config.vegetationGammaDbPerM, am)
        val asm = PathAssembler(ctx)
        val paths = ArrayList<PropagationPath>(4)
        val warnings = baseWarnings(prof).apply { addAll(p.notes) }
        var alt = Alternatives(null, null)
        if (crossings.isEmpty()) {
            val type = if (surface.actual.lineOfSight) PathType.DIRECT_LOS else PathType.DIRECT_OBSTRUCTED_TERRAIN
            val conf = if (surface.actual.lineOfSight) CONFIDENCE_LOS else CONFIDENCE_TERRAIN
            paths += asm.overEdge(type, surface.actual, surface.lossDb, vegDb, conf)
        } else {
            paths += asm.overEdge(PathType.DIFFRACTED, surface.actual, surface.lossDb, 0.0, CONFIDENCE_ROOFTOP)
            // Penetration and corner paths follow the straight ray, so they exist only while terrain leaves it open.
            if (terrain.actual.lineOfSight) {
                alt = buildingAlternatives(p, crossings, terrain, vegDb, asm, paths, warnings)
            }
        }
        val losses =
            MechanismLosses(
                P525.fsplDb(ctx.geometry.distance3dM, f),
                terrain,
                surface,
                alt.corner,
                alt.penetration,
                p.entryTx,
                p.entryRx,
                vegDepth,
                vegDb,
                null,
            )
        val edges = edges(prof, surface.actual)
        return result(p, FresnelAnalysis.analyze(prof), crossings.size, losses, paths, edges, warnings, false)
    }

    private data class Alternatives(val penetration: PenetrationLoss?, val corner: CornerPath?)

    /** The penetration path (terrain diffraction + walls, no building diffraction) and the corner path. */
    private fun buildingAlternatives(
        p: Partial,
        crossings: List<BuildingCrossing>,
        terrain: DeltaBullingtonResult,
        vegDb: Double,
        asm: PathAssembler,
        paths: MutableList<PropagationPath>,
        warnings: MutableList<String>,
    ): Alternatives {
        val ctx = p.ctx
        val cosEl = cos(ctx.geometry.elevationAngleDeg * PI / 180.0)
        val pen = walls.loss(crossings, ctx.a.xy, ctx.b.xy, cosEl, ctx.frequencyMHz / 1000.0, config.vertical)
        if (pen.extrapolatedMaterials) warnings += "P.2040 material fits extrapolated below 1 GHz"
        val conf = if (pen.unknownMaterialBuildings > 0) CONFIDENCE_PEN_UNKNOWN else CONFIDENCE_PEN_KNOWN
        paths += asm.direct(PathType.PENETRATION, terrain.lossDb, pen.statistics.meanDb, vegDb, conf)
        val lambda = P525.wavelengthM(ctx.frequencyMHz)
        val corner =
            if (config.includeCornerDiffraction) {
                corners.best(ctx.a, ctx.b, crossings.map { it.building }, p.hosts, lambda)
            } else {
                null
            }
        corner?.let { paths += asm.corner(it, CONFIDENCE_CORNER) }
        return Alternatives(pen, corner)
    }

    /** Fast mode: terrain-only delta-Bullington plus the P.2108 terminal clutter allowance, flagged statistical. */
    private fun fast(p: Partial, tx: Endpoint, rx: Endpoint): DirectPathResult {
        val prof = p.profile
        val fGHz = p.ctx.frequencyMHz / 1000.0
        val terrain = deltaBullington(prof, prof.terrainM, p.ctx)
        val env = config.fastClutterEnvironment
        val morph = scene.morphology.takeIf { config.fastClutterFromBuildings }
        fun terminal(h: Double, xy: Vec2): Double = morph?.at(xy, config.clutterRadiusM)?.let {
            P2108.terminalLossDb(h, fGHz, it.clutterHeightM, it.streetWidthM)
        } ?: P2108.terminalLossDb(h, fGHz, env)
        val clutter = terminal(tx.heightAglM, p.ctx.a.xy) + terminal(rx.heightAglM, p.ctx.b.xy)
        val warnings = baseWarnings(prof)
        if (morph == null && P2108.clutterHeightM(env) == null) {
            warnings += "fast mode: environment unknown, no clutter allowance"
        }
        val type = if (terrain.actual.lineOfSight) PathType.DIRECT_LOS else PathType.DIRECT_OBSTRUCTED_TERRAIN
        val path = PathAssembler(p.ctx).statistical(type, terrain.lossDb + clutter, CONFIDENCE_FAST)
        val losses = MechanismLosses(path.freeSpaceLossDb, terrain, null, null, null, null, null, 0.0, 0.0, clutter)
        val edges = edges(prof, terrain.actual)
        return result(p, FresnelAnalysis.analyze(prof), null, losses, listOf(path), edges, warnings, true)
    }

    private fun deltaBullington(prof: SurfaceProfile, heights: DoubleArray, ctx: PathContext) = DeltaBullington.compute(
        prof.distanceM,
        heights,
        prof.size,
        ctx.a.heightM,
        ctx.b.heightM,
        ctx.frequencyMHz,
        diffraction,
    )

    private fun result(
        p: Partial,
        fresnel: FresnelSummary,
        obstructing: Int?,
        losses: MechanismLosses,
        paths: List<PropagationPath>,
        edges: List<DiffractionEdge>,
        warnings: List<String>,
        fast: Boolean,
    ) = DirectPathResult(
        p.ctx.geometry,
        fresnel,
        obstructing,
        losses,
        paths,
        paths.maxBy { it.receivedPowerDbm },
        p.profile,
        edges,
        warnings,
        fast,
    )

    /** The Bullington edges for path inspection. */
    private fun edges(prof: SurfaceProfile, bull: BullingtonResult): List<DiffractionEdge> {
        val out = ArrayList<DiffractionEdge>(3)
        if (!bull.lineOfSight) {
            val t = bull.txEdgeIndex
            val r = bull.rxEdgeIndex
            out += DiffractionEdge(EdgeRole.TX_HORIZON, t, prof.distanceM[t], prof.surfaceM[t])
            out += DiffractionEdge(EdgeRole.RX_HORIZON, r, prof.distanceM[r], prof.surfaceM[r])
        }
        val idx = if (bull.lineOfSight && bull.txEdgeIndex >= 0) bull.txEdgeIndex else null
        out += DiffractionEdge(EdgeRole.BULLINGTON_POINT, idx, bull.breakpointM, bull.breakpointHeightM)
        return out
    }

    private fun baseWarnings(prof: SurfaceProfile): MutableList<String> {
        val w = ArrayList<String>()
        if (prof.geometry.terrainGapCount > 0) w += "${prof.geometry.terrainGapCount} profile samples had no DEM data"
        if (scene.terrain.info.name == FLAT_TERRAIN_NAME) w += "terrain is the flat assumption, not a DEM"
        return w
    }

    /** The building whose prism contains the terminal (an indoor terminal), if any. */
    private fun hostBuilding(p: RayPoint): LocalBuilding? =
        scene.buildingIndex.query(Bounds2(p.xy.x, p.xy.y, p.xy.x, p.xy.y)).firstOrNull {
            p.heightM >= it.baseM && p.heightM <= it.roofM && Polygons.contains(it.ring, p.xy)
        }

    companion object {
        /** Ranking weights for the multipath aggregator (deterministic > uncertain), not probabilities. */
        const val CONFIDENCE_LOS = 0.9
        const val CONFIDENCE_TERRAIN = 0.7
        const val CONFIDENCE_ROOFTOP = 0.6
        const val CONFIDENCE_CORNER = 0.5
        const val CONFIDENCE_PEN_KNOWN = 0.5
        const val CONFIDENCE_PEN_UNKNOWN = 0.3
        const val CONFIDENCE_FAST = 0.4
        const val MIN_LENGTH_M = 0.1
        private const val FLAT_TERRAIN_NAME = "flat-assumption"
    }
}

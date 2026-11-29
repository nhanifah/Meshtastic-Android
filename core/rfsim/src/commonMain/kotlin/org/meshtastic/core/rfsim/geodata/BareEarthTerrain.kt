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

package org.meshtastic.core.rfsim.geodata

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.LocalFrame
import org.meshtastic.core.rfsim.model.Building
import org.meshtastic.core.rfsim.model.SceneWarning
import org.meshtastic.core.rfsim.model.TerrainModel
import org.meshtastic.core.rfsim.model.TerrainSurfaceKind
import org.meshtastic.core.rfsim.model.VegetationArea

/**
 * Settings of [BareEarthTerrain]. All are documented assumptions, none is fitted to measurements.
 *
 * @property cellM estimation grid step; null = the DSM's resolution (30 m when the dataset does not say).
 * @property groundMaxCoverage a cell is taken as ground when the building + canopy footprint coverage of a window two
 *   cells wide centred on it (the cell plus half a cell all round: the DSM's own point spread) is at most this.
 * @property subsamplesPerAxis footprint coverage is measured on this many points per cell axis.
 * @property searchRadiiM ground cells are gathered within the first radius that yields [minGroundCells].
 * @property outlierK ground cells whose plane residual exceeds K·max(1.4826·MAD, [minScaleM]) are dropped and the plane
 *   refitted once (robust against cars, kiosks and unmapped roofs counted as ground).
 */
data class BareEarthConfig(
    val cellM: Double? = null,
    val groundMaxCoverage: Double = 0.10,
    val subsamplesPerAxis: Int = 4,
    val searchRadiiM: List<Double> = listOf(60.0, 120.0, 240.0, 480.0),
    val minGroundCells: Int = 8,
    val outlierK: Double = 2.5,
    val minScaleM: Double = 0.5,
    val maxCells: Int = 4_000_000,
) {
    init {
        require(searchRadiiM.isNotEmpty() && minGroundCells >= 3 && subsamplesPerAxis >= 1)
    }
}

/** How the ground of one estimation cell was obtained. */
enum class GroundProvenance {
    /** Low footprint coverage: the DSM value is the ground. */
    DSM_GROUND,

    /** Robust, inverse-distance-weighted plane through nearby ground cells, evaluated at the cell. */
    PLANE_FIT,

    /** Weighted mean of nearby ground cells (too few or collinear cells for a plane). */
    WEIGHTED_MEAN,

    /** Covered, but no ground cell within the largest search radius: the DSM is kept (and counted). */
    NO_GROUND_NEARBY,

    /** The DSM has no data at the cell centre. */
    NO_DATA,
}

/** The estimate at one cell: [loweringM] = DSM − ground ≥ 0, [sigmaM] its 1σ uncertainty (0 on ground cells). */
data class BareEarthCell(
    val provenance: GroundProvenance,
    val coverage: Double,
    val dsmM: Double?,
    val groundM: Double?,
    val loweringM: Double,
    val sigmaM: Double,
    /** True when the fitted ground came out above the DSM and was clamped to it (ground is never raised). */
    val clamped: Boolean,
)

/** Summary of a bare-earth estimate; lowering statistics are over the filled (PLANE_FIT / WEIGHTED_MEAN) cells. */
data class BareEarthStats(
    val cellM: Double,
    val cells: Int,
    val groundCells: Int,
    val filledCells: Int,
    val noGroundNearbyCells: Int,
    val noDataCells: Int,
    val clampedCells: Int,
    val meanLoweringM: Double,
    val p90LoweringM: Double,
    val maxLoweringM: Double,
    val meanSigmaM: Double,
)

/**
 * Bare-earth terrain estimated from a digital SURFACE model. Copernicus GLO-30 and SRTM are radar DSMs that include
 * building mass and canopy; the scene stacks OSM buildings and vegetation on the terrain (`surface = terrain +
 * height`), so a DSM counts them twice and puts bumps where buildings stand. The DSM is resampled on a local grid;
 * cells whose building + canopy coverage is low are ground; every other cell gets a robust local plane through the
 * surrounding ground cells (inverse-distance weights 1/(r² + cell²), slope-aware so hillsides are not flattened; the
 * mask-and- interpolate scheme of DSM→DTM conversion, with the mask taken from the mapped footprints instead of being
 * inferred from the heights), and is clamped to the DSM: the ground is never raised. Heights are the DSM minus the
 * bilinearly interpolated lowering, so ground cells keep the DSM's own detail and nothing changes away from footprints.
 *
 * Limits: ground cells still carry cars, street trees not in OSM and the DSM's radar noise; unmapped buildings stay in
 * the DSM; a covered area wider than the largest search radius keeps its DSM value
 * ([GroundProvenance.NO_GROUND_NEARBY]).
 */
class BareEarthTerrain
internal constructor(
    val source: TerrainModel,
    private val grid: BareEarthGrid,
    val stats: BareEarthStats,
) : TerrainModel {
    override val datum = source.datum

    override val info =
        source.info.copy(
            version = "${source.info.version}; ground estimated under buildings/canopy (${grid.cellM} m grid)",
            surfaceKind = TerrainSurfaceKind.DTM,
        )

    override fun elevationM(p: LatLon): Double? = source.elevationM(p)?.let { it - grid.loweringAt(p) }

    /** The estimate at the cell containing [p]; null outside the estimation grid (heights there are the DSM's). */
    fun cell(p: LatLon): BareEarthCell? = grid.cell(p)

    /** The [GeoWarnings.TERRAIN_DSM_GROUND_ESTIMATED] note for the scene. */
    fun warning(): SceneWarning {
        val s = stats
        return SceneWarning(
            GeoWarnings.TERRAIN_DSM_GROUND_ESTIMATED,
            "${source.info.name} is a surface model: ground estimated under buildings/canopy in ${s.filledCells} of " +
                "${s.cells} cells (${s.cellM} m); lowering mean ${r1(s.meanLoweringM)} m, P90 ${r1(s.p90LoweringM)} " +
                "m, max ${r1(s.maxLoweringM)} m, mean σ ${r1(s.meanSigmaM)} m; " +
                "${s.noGroundNearbyCells} covered cells without ground nearby kept the DSM",
        )
    }

    companion object {
        /**
         * Builds the estimate over the extent of [buildings] and [vegetation] (plus the largest search radius) in
         * [frame]; null when there are no footprints, i.e. nothing to remove.
         */
        fun build(
            dsm: TerrainModel,
            frame: LocalFrame,
            buildings: List<Building>,
            vegetation: List<VegetationArea>,
            config: BareEarthConfig = BareEarthConfig(),
        ): BareEarthTerrain? {
            val rings =
                buildings.map { b -> b.outer.map { frame.toLocal(it).xy } } +
                    vegetation.map { v -> v.outer.map { frame.toLocal(it).xy } }
            val grid = BareEarthGrid.of(dsm, frame, rings.filter { it.size >= 3 }, config) ?: return null
            GroundFill(grid, config).run()
            return BareEarthTerrain(dsm, grid, grid.stats())
        }

        private fun r1(v: Double) = if (v.isFinite()) (kotlin.math.round(v * 10) / 10).toString() else "n/a"
    }
}

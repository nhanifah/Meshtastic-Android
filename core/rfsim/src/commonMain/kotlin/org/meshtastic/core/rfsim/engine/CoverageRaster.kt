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

import org.meshtastic.core.rfsim.geo.LatLon

/**
 * Raster layers. Flags are 1/0; [DOMINANT_MECHANISM] is the [org.meshtastic.core.rfsim.model.PathType] ordinal;
 * [BUILDING_SHADOW] is NaN where buildings were not traced (FAST); [TRAINING_SUPPORT] is NaN without a kriging field (1
 * = inside its support radius); [SAMPLE_SIZE_M] is the side of the block whose sample fills the cell.
 */
enum class RasterLayer {
    MEDIAN_RSSI_DBM,
    P10_RSSI_DBM,
    P90_RSSI_DBM,
    SNR_DB,
    SINR_DB,
    RECEPTION_PROBABILITY,
    LINK_MARGIN_DB,
    LOS,
    FRESNEL_CLEARANCE_RATIO,
    BUILDING_SHADOW,
    REFLECTION_GAIN_DB,
    DIFFRACTION_ASSISTED,
    UNCERTAINTY_DB,
    TRAINING_SUPPORT,
    DOMINANT_MECHANISM,
    PATH_GAIN_DB,
    SAMPLE_SIZE_M,
}

/**
 * A georeferenced multi-layer raster ([grid]). Every layer is a row-major `FloatArray` of `grid.size`; NaN means not
 * computed (outside the radius, no DEM data, or not reached before cancellation). Values are never smoothed or
 * interpolated: a fine cell holds the value of the finest sample whose block covers it.
 */
class CoverageRaster internal constructor(val grid: CoverageGrid, private val data: Map<RasterLayer, FloatArray>) {
    val bounds: GeoBounds
        get() = grid.bounds

    /** A copy of [layer]. */
    fun layer(layer: RasterLayer): FloatArray = data.getValue(layer).copyOf()

    /** A copy of the layer named [name] (a [RasterLayer] name). */
    fun layer(name: String): FloatArray = layer(RasterLayer.valueOf(name))

    fun value(layer: RasterLayer, i: Int, j: Int): Float = data.getValue(layer)[grid.index(i, j)]

    /** Value of [layer] in the cell containing [p]; NaN outside the grid or where nothing was computed. */
    fun valueAt(layer: RasterLayer, p: LatLon): Float =
        grid.cellOf(p)?.let { (i, j) -> value(layer, i, j) } ?: Float.NaN

    /**
     * [layer] resampled (nearest cell, never interpolated) onto a [width] × [height] latitude/longitude image of [box],
     * row 0 at the north edge, for draping over a Web or geographic map. NaN where the raster has no value.
     */
    fun resample(layer: RasterLayer, width: Int, height: Int, box: GeoBounds = bounds): FloatArray {
        require(width > 0 && height > 0) { "empty image" }
        val src = data.getValue(layer)
        val out = FloatArray(width * height) { Float.NaN }
        for (row in 0 until height) {
            val lat = box.north - (row + HALF) / height * (box.north - box.south)
            for (col in 0 until width) {
                val lon = box.west + (col + HALF) / width * (box.east - box.west)
                grid.cellOf(LatLon(lat, lon))?.let { (i, j) -> out[row * width + col] = src[grid.index(i, j)] }
            }
        }
        return out
    }

    /** Number of cells holding a value in [layer]. */
    fun computedCells(layer: RasterLayer = RasterLayer.MEDIAN_RSSI_DBM): Int =
        data.getValue(layer).count { !it.isNaN() }

    companion object {
        /**
         * Fills each fine cell within [radiusM] of [txX], [txY] (grid plane) from its owning sample ([owners]: sample
         * index per fine cell, −1 = none).
         */
        internal fun build(
            grid: CoverageGrid,
            samples: List<CellSample>,
            owners: IntArray,
            txX: Double,
            txY: Double,
            radiusM: Double,
        ): CoverageRaster {
            val layers = RasterLayer.entries.associateWith { FloatArray(grid.size) { Float.NaN } }
            val arrays = RasterLayer.entries.map { layers.getValue(it) }
            for (j in 0 until grid.rows) {
                for (i in 0 until grid.cols) {
                    val idx = grid.index(i, j)
                    val owner = owners[idx]
                    val c = grid.centerXY(i, j)
                    val dx = c.x - txX
                    val dy = c.y - txY
                    if (owner >= 0 && dx * dx + dy * dy <= radiusM * radiusM) {
                        write(arrays, idx, samples[owner], grid.cellSizeM)
                    }
                }
            }
            return CoverageRaster(grid, layers)
        }

        private fun write(arrays: List<FloatArray>, idx: Int, s: CellSample, cellM: Double) {
            arrays[RasterLayer.SAMPLE_SIZE_M.ordinal][idx] = (cellM * (1 shl s.level)).toFloat()
            val p = s.physics ?: return
            val l = s.layers ?: return
            val values =
                doubleArrayOf(
                    l.medianRssiDbm,
                    l.p10RssiDbm,
                    l.p90RssiDbm,
                    l.snrDb,
                    l.sinrDb,
                    l.receptionProbability,
                    l.marginDb,
                    flag(p.lineOfSight),
                    p.minClearanceRatio,
                    if (p.obstructingBuildings < 0) Double.NaN else flag(p.buildingShadow),
                    p.reflectionGainDb,
                    flag(p.diffractionAssisted),
                    l.uncertainty.totalDb,
                    l.trainingSupported?.let(::flag) ?: Double.NaN,
                    p.dominantType?.ordinal?.toDouble() ?: Double.NaN,
                    p.pathGainDb,
                )
            for (k in values.indices) arrays[k][idx] = values[k].toFloat()
        }

        private fun flag(b: Boolean): Double = if (b) 1.0 else 0.0

        private const val HALF = 0.5
    }
}

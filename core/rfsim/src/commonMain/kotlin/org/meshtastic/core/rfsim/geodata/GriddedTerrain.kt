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
package org.meshtastic.core.rfsim.geodata

import kotlinx.serialization.Serializable
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.TerrainModel
import org.meshtastic.core.rfsim.model.VerticalDatum
import kotlin.math.floor

/**
 * A north-up GDAL geotransform in degrees: pixel (col, row) has its top-left corner at (originLon + col·pixelWidthDeg,
 * originLat + row·pixelHeightDeg); [pixelHeightDeg] is negative for north-up rasters. Rotated rasters (GDAL GT[2],
 * GT[4] ≠ 0) are not supported.
 */
@Serializable
data class GeoTransform(
    val originLon: Double,
    val pixelWidthDeg: Double,
    val originLat: Double,
    val pixelHeightDeg: Double,
) {
    init {
        require(pixelWidthDeg != 0.0 && pixelHeightDeg != 0.0) { "zero pixel size" }
    }
}

/**
 * An in-memory elevation raster ([values] row-major, row 0 at [GeoTransform.originLat]) sampled with bilinear
 * interpolation between sample centres. With [pixelIsPoint] false (GDAL "PixelIsArea", the GeoTIFF default) the sample
 * of pixel (c, r) sits at its cell centre; with true (SRTM `.hgt`, "PixelIsPoint") it sits on the corner grid.
 *
 * Returns null outside the raster and wherever a sample with non-zero bilinear weight is [nodata] or NaN — a hole is
 * never filled by interpolating across it. Values are in [datum] (orthometric for DEMs).
 */
class GriddedTerrain(
    val rows: Int,
    val cols: Int,
    val transform: GeoTransform,
    private val values: FloatArray,
    val nodata: Float?,
    override val datum: VerticalDatum,
    override val info: DatasetInfo,
    val pixelIsPoint: Boolean = false,
) : TerrainModel {
    init {
        require(rows > 0 && cols > 0) { "empty raster" }
        require(values.size.toLong() == rows.toLong() * cols) { "values.size ${values.size} != $rows×$cols" }
    }

    private val offset = if (pixelIsPoint) 0.0 else HALF

    override fun elevationM(p: LatLon): Double? {
        // Continuous sample coordinates: integer values sit exactly on a sample.
        val fc = (p.longitude - transform.originLon) / transform.pixelWidthDeg - offset
        val fr = (p.latitude - transform.originLat) / transform.pixelHeightDeg - offset
        val lo = -offset
        val inside = fc >= lo && fr >= lo && fc <= cols - 1 + offset && fr <= rows - 1 + offset
        return if (inside) bilinear(fc.coerceIn(0.0, cols - 1.0), fr.coerceIn(0.0, rows - 1.0)) else null
    }

    /** Raw sample, or null for nodata. */
    fun sample(row: Int, col: Int): Double? {
        val v = values[row * cols + col]
        return if (v.isNaN() || v == nodata) null else v.toDouble()
    }

    private fun bilinear(fc: Double, fr: Double): Double? {
        val c0 = floor(fc).toInt().coerceAtMost(cols - 2).coerceAtLeast(0)
        val r0 = floor(fr).toInt().coerceAtMost(rows - 2).coerceAtLeast(0)
        val tx = if (cols == 1) 0.0 else fc - c0
        val ty = if (rows == 1) 0.0 else fr - r0
        var acc = 0.0
        var valid = true
        // The four corners, k = 2·dr + dc; no allocation on this hot path.
        for (k in 0 until CORNERS) {
            val dc = k and 1
            val dr = k shr 1
            val w = (if (dc == 0) 1 - tx else tx) * (if (dr == 0) 1 - ty else ty)
            if (w > 0.0) {
                val v = sample((r0 + dr).coerceAtMost(rows - 1), (c0 + dc).coerceAtMost(cols - 1))
                if (v == null) valid = false else acc += w * v
            }
        }
        return if (valid) acc else null
    }

    private companion object {
        const val HALF = 0.5
        const val CORNERS = 4
    }
}

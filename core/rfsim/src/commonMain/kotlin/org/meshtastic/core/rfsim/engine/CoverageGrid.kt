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

import kotlinx.serialization.Serializable
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.LocalFrame
import org.meshtastic.core.rfsim.geo.Vec2
import org.meshtastic.core.rfsim.geo.Vec3
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/** A WGS84 bounding box in degrees. */
@Serializable data class GeoBounds(val south: Double, val west: Double, val north: Double, val east: Double)

/**
 * The georeference of a coverage raster: a square-cell grid on the ENU tangent plane of [origin] (east = x, north = y),
 * [cols] × [rows] cells of [cellSizeM], centred on the origin. Cell (i, j) has its centre at x = (i − cols/2 + ½)·c, y
 * = (j − rows/2 + ½)·c; row 0 is the southernmost; arrays are row-major `j·cols + i`. It is a planar grid, not a
 * lat/lon grid: [cellCenter] gives each centre's WGS84 position (the tangent-plane departure from the ellipsoid is
 * below 0.1 m horizontally at 20 km). Coarse refinement levels group 2^level × 2^level cells.
 */
class CoverageGrid(val origin: LatLon, val cellSizeM: Double, val cols: Int, val rows: Int) {
    init {
        require(cellSizeM > 0 && cols > 0 && rows > 0) { "empty grid" }
    }

    val frame: LocalFrame = LocalFrame(origin)

    val size: Int
        get() = cols * rows

    fun index(i: Int, j: Int): Int = j * cols + i

    fun centerXY(i: Int, j: Int): Vec2 = Vec2((i - cols / 2 + HALF) * cellSizeM, (j - rows / 2 + HALF) * cellSizeM)

    fun cellCenter(i: Int, j: Int): LatLon = toGeo(centerXY(i, j))

    fun toGeo(xy: Vec2): LatLon = frame.toGeo(Vec3(xy.x, xy.y, 0.0)).first

    fun toXY(p: LatLon): Vec2 = frame.toLocal(p).xy

    /** Column and row of the cell containing [p], or null outside the grid. */
    fun cellOf(p: LatLon): Pair<Int, Int>? {
        val xy = toXY(p)
        val i = floor(xy.x / cellSizeM).toInt() + cols / 2
        val j = floor(xy.y / cellSizeM).toInt() + rows / 2
        return if (i in 0 until cols && j in 0 until rows) i to j else null
    }

    /** Corner-to-corner WGS84 box of the whole grid. */
    val bounds: GeoBounds by lazy {
        val hx = cols / 2.0 * cellSizeM
        val hy = rows / 2.0 * cellSizeM
        val corners = listOf(Vec2(-hx, -hy), Vec2(hx, -hy), Vec2(hx, hy), Vec2(-hx, hy)).map(::toGeo)
        GeoBounds(
            corners.minOf { it.latitude },
            corners.minOf { it.longitude },
            corners.maxOf { it.latitude },
            corners.maxOf { it.longitude },
        )
    }

    /** Planar distance from the nearest point of the fine-cell block [i0, i1) × [j0, j1) to [p], meters. */
    fun blockMinDistanceM(i0: Int, j0: Int, i1: Int, j1: Int, p: Vec2): Double {
        val x0 = (i0 - cols / 2) * cellSizeM
        val x1 = (i1 - cols / 2) * cellSizeM
        val y0 = (j0 - rows / 2) * cellSizeM
        val y1 = (j1 - rows / 2) * cellSizeM
        val dx = max(0.0, max(x0 - p.x, p.x - x1))
        val dy = max(0.0, max(y0 - p.y, p.y - y1))
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    /** Centre of the fine-cell block [i0, i1) × [j0, j1) on the plane. */
    fun blockCenterXY(i0: Int, j0: Int, i1: Int, j1: Int): Vec2 =
        Vec2(((i0 + i1) / 2.0 - cols / 2) * cellSizeM, ((j0 + j1) / 2.0 - rows / 2) * cellSizeM)

    companion object {
        private const val HALF = 0.5

        /**
         * A square grid centred on [center] covering a disc of [radiusM], with a side divisible by 2^[levels] so every
         * coarse block is whole.
         */
        fun around(center: LatLon, radiusM: Double, cellSizeM: Double, levels: Int): CoverageGrid {
            val block = 1 shl levels
            val half = ceil(radiusM / (cellSizeM * block)).toInt() * block
            return CoverageGrid(center, cellSizeM, 2 * half, 2 * half)
        }

        /** Smallest grid centred on the mean of [centers] containing every disc. */
        fun covering(centers: List<Pair<LatLon, Double>>, cellSizeM: Double, levels: Int): CoverageGrid {
            require(centers.isNotEmpty()) { "no transmitters" }
            val origin =
                LatLon(
                    centers.sumOf { it.first.latitude } / centers.size,
                    centers.sumOf { it.first.longitude } / centers.size,
                )
            val f = LocalFrame(origin)
            var reach = 0.0
            for ((c, r) in centers) {
                val v = f.toLocal(c)
                reach = max(reach, max(kotlin.math.abs(v.x), kotlin.math.abs(v.y)) + r)
            }
            return around(origin, reach, cellSizeM, levels)
        }
    }
}

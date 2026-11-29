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

import org.meshtastic.core.rfsim.geo.Bounds2
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.LocalFrame
import org.meshtastic.core.rfsim.geo.Polygons
import org.meshtastic.core.rfsim.geo.Vec2
import org.meshtastic.core.rfsim.geo.Vec3
import org.meshtastic.core.rfsim.model.TerrainModel
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The regular estimation grid of [BareEarthTerrain] in the scene's local frame: cell (i, j) is centred at (x0 + (i +
 * ½)·cellM, y0 + (j + ½)·cellM), row-major with i east. Holds the DSM at the centres, the footprint coverage, and the
 * fill results written by [GroundFill].
 */
internal class BareEarthGrid(
    val frame: LocalFrame,
    val x0: Double,
    val y0: Double,
    val cellM: Double,
    val nx: Int,
    val ny: Int,
) {
    val dsm = DoubleArray(nx * ny) { Double.NaN }
    val coverage = FloatArray(nx * ny)
    val lowering = DoubleArray(nx * ny)
    val sigma = DoubleArray(nx * ny)
    val provenance = arrayOfNulls<GroundProvenance>(nx * ny)
    val clamped = BooleanArray(nx * ny)

    fun index(i: Int, j: Int) = j * nx + i

    /** Lowering at [p], bilinear between cell centres; 0 outside the grid (the DSM is used unchanged there). */
    fun loweringAt(p: LatLon): Double {
        val v = frame.toLocal(p)
        val fx = (v.x - x0) / cellM - 0.5
        val fy = (v.y - y0) / cellM - 0.5
        if (fx !in -0.5..nx - 0.5 || fy !in -0.5..ny - 0.5) return 0.0
        val cx = fx.coerceIn(0.0, nx - 1.0)
        val cy = fy.coerceIn(0.0, ny - 1.0)
        val i0 = floor(cx).toInt().coerceAtMost(max(nx - 2, 0))
        val j0 = floor(cy).toInt().coerceAtMost(max(ny - 2, 0))
        val tx = if (nx == 1) 0.0 else cx - i0
        val ty = if (ny == 1) 0.0 else cy - j0
        var acc = 0.0
        for (k in 0 until CORNERS) {
            val di = k and 1
            val dj = k shr 1
            val w = (if (di == 0) 1 - tx else tx) * (if (dj == 0) 1 - ty else ty)
            if (w > 0.0) acc += w * lowering[index(min(i0 + di, nx - 1), min(j0 + dj, ny - 1))]
        }
        return acc
    }

    /** The cell containing [p], or null outside the grid. */
    fun cell(p: LatLon): BareEarthCell? {
        val v = frame.toLocal(p)
        val i = floor((v.x - x0) / cellM).toInt()
        val j = floor((v.y - y0) / cellM).toInt()
        if (i !in 0 until nx || j !in 0 until ny) return null
        val k = index(i, j)
        val d = dsm[k].takeIf { !it.isNaN() }
        return BareEarthCell(
            provenance[k] ?: GroundProvenance.NO_DATA,
            coverage[k].toDouble(),
            d,
            d?.let { it - lowering[k] },
            lowering[k],
            sigma[k],
            clamped[k],
        )
    }

    fun stats(): BareEarthStats {
        val filled =
            provenance.indices.filter {
                provenance[it] == GroundProvenance.PLANE_FIT || provenance[it] == GroundProvenance.WEIGHTED_MEAN
            }
        val low = filled.map { lowering[it] }.sorted()
        return BareEarthStats(
            cellM = cellM,
            cells = nx * ny,
            groundCells = provenance.count { it == GroundProvenance.DSM_GROUND },
            filledCells = filled.size,
            noGroundNearbyCells = provenance.count { it == GroundProvenance.NO_GROUND_NEARBY },
            noDataCells = provenance.count { it == GroundProvenance.NO_DATA || it == null },
            clampedCells = clamped.count { it },
            meanLoweringM = if (low.isEmpty()) 0.0 else low.average(),
            p90LoweringM = if (low.isEmpty()) 0.0 else low[((low.size - 1) * 0.9).toInt()],
            maxLoweringM = low.lastOrNull() ?: 0.0,
            meanSigmaM = if (filled.isEmpty()) 0.0 else filled.sumOf { sigma[it] } / filled.size,
        )
    }

    companion object {
        private const val CORNERS = 4

        /** The grid over [rings] (+ the largest search radius), DSM sampled and coverage rasterized; null if empty. */
        fun of(dsm: TerrainModel, frame: LocalFrame, rings: List<List<Vec2>>, config: BareEarthConfig): BareEarthGrid? {
            if (rings.isEmpty()) return null
            val box = rings.map { Bounds2.of(it) }.reduce { a, b -> a.union(b) }.expand(config.searchRadiiM.max())
            val w = box.maxX - box.minX
            val h = box.maxY - box.minY
            var cell = config.cellM ?: dsm.info.resolutionM?.takeIf { it > 0 } ?: DEFAULT_CELL_M
            if (w * h / (cell * cell) > config.maxCells) cell = sqrt(w * h / config.maxCells)
            val grid = BareEarthGrid(frame, box.minX, box.minY, cell, ceil(w / cell).toInt(), ceil(h / cell).toInt())
            grid.sampleDsm(dsm)
            grid.rasterize(rings, config.subsamplesPerAxis)
            return grid
        }

        private const val DEFAULT_CELL_M = 30.0
    }

    private fun sampleDsm(model: TerrainModel) {
        for (j in 0 until ny) {
            for (i in 0 until nx) {
                val c = Vec3(x0 + (i + 0.5) * cellM, y0 + (j + 0.5) * cellM, 0.0)
                dsm[index(i, j)] = model.elevationM(frame.toGeo(c).first) ?: Double.NaN
            }
        }
    }

    /** Fraction of each cell's s×s sub-sample points inside any ring (overlaps clamped to 1). */
    private fun rasterize(rings: List<List<Vec2>>, s: Int) {
        val step = cellM / s
        val per = 1f / (s * s)
        for (ring in rings) {
            val b = Bounds2.of(ring)
            val i0 = floor((b.minX - x0) / cellM).toInt().coerceIn(0, nx - 1)
            val i1 = floor((b.maxX - x0) / cellM).toInt().coerceIn(0, nx - 1)
            val j0 = floor((b.minY - y0) / cellM).toInt().coerceIn(0, ny - 1)
            val j1 = floor((b.maxY - y0) / cellM).toInt().coerceIn(0, ny - 1)
            for (j in j0..j1) {
                for (i in i0..i1) {
                    val k = index(i, j)
                    coverage[k] = min(1f, coverage[k] + hits(ring, b, i, j, s, step) * per)
                }
            }
        }
    }

    private fun hits(ring: List<Vec2>, b: Bounds2, i: Int, j: Int, s: Int, step: Double): Int {
        var n = 0
        for (k in 0 until s * s) {
            val p = Vec2(x0 + i * cellM + (k % s + 0.5) * step, y0 + j * cellM + (k / s + 0.5) * step)
            if (p.x in b.minX..b.maxX && p.y in b.minY..b.maxY && Polygons.contains(ring, p)) n++
        }
        return n
    }
}

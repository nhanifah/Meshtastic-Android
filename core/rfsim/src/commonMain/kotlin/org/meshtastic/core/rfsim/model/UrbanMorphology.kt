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
package org.meshtastic.core.rfsim.model

import org.meshtastic.core.rfsim.geo.Vec2
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Urban form around one point, from building footprints: the parameters a statistical clutter model takes instead of
 * the buildings themselves.
 *
 * @property builtFraction λp, plan area of buildings / ground area of the neighbourhood (0..1).
 * @property clutterHeightM R, the area-weighted mean building height (meters above ground); null where there are fewer
 *   than [UrbanMorphology.MIN_BUILDINGS] buildings or λp < [UrbanMorphology.MIN_BUILT_FRACTION] (open ground).
 * @property streetWidthM ws, the open gap between buildings of a regular block layout with the same λp and mean
 *   footprint a²: ws = a (1/√λp − 1), clamped to [UrbanMorphology.MIN_STREET_M]..[UrbanMorphology.MAX_STREET_M].
 */
data class UrbanParameters(
    val builtFraction: Double,
    val clutterHeightM: Double?,
    val streetWidthM: Double,
    val meanFootprintM2: Double,
    val buildings: Int,
)

/**
 * Building footprints summarised on a [cellM] grid of the scene plane: per cell the plan area, the area × height and
 * the count of the buildings whose centroid falls in it. A query sums the cells whose centre lies within the radius, so
 * it costs a few hundred additions however many buildings the scene holds — the buildings are reduced to their height
 * and volume statistics and never traced.
 *
 * Built once per scene (linear in the buildings). Centroid assignment smears a large footprint over its cell only; with
 * the default 25 m cells and a 150 m query radius that error is small against the neighbourhood.
 */
@Suppress("LongParameterList") // the grid and its three per-cell arrays
class UrbanMorphology
private constructor(
    private val cellM: Double,
    private val x0: Double,
    private val y0: Double,
    private val cols: Int,
    private val rows: Int,
    private val area: DoubleArray,
    private val areaHeight: DoubleArray,
    private val count: IntArray,
) {
    /** The urban parameters of the disc of [radiusM] around [p] (scene plane). */
    fun at(p: Vec2, radiusM: Double = DEFAULT_RADIUS_M): UrbanParameters {
        var a = 0.0
        var ah = 0.0
        var n = 0
        val r2 = radiusM * radiusM
        val i0 = floor((p.x - radiusM - x0) / cellM).toInt().coerceAtLeast(0)
        val i1 = floor((p.x + radiusM - x0) / cellM).toInt().coerceAtMost(cols - 1)
        val j0 = floor((p.y - radiusM - y0) / cellM).toInt().coerceAtLeast(0)
        val j1 = floor((p.y + radiusM - y0) / cellM).toInt().coerceAtMost(rows - 1)
        for (j in j0..j1) {
            val cy = y0 + (j + HALF) * cellM - p.y
            for (i in i0..i1) {
                val cx = x0 + (i + HALF) * cellM - p.x
                if (cx * cx + cy * cy > r2) continue
                val k = j * cols + i
                a += area[k]
                ah += areaHeight[k]
                n += count[k]
            }
        }
        val ground = PI * r2
        val lambda = (a / ground).coerceIn(0.0, MAX_BUILT_FRACTION)
        val mean = if (n > 0) a / n else 0.0
        val built = n >= MIN_BUILDINGS && lambda >= MIN_BUILT_FRACTION
        val street =
            if (built) {
                (sqrt(mean) * (1 / sqrt(lambda) - 1)).coerceIn(MIN_STREET_M, MAX_STREET_M)
            } else {
                MAX_STREET_M
            }
        return UrbanParameters(lambda, if (built) ah / a else null, street, mean, n)
    }

    companion object {
        const val DEFAULT_CELL_M = 25.0
        const val DEFAULT_RADIUS_M = 150.0
        const val MIN_BUILDINGS = 3
        const val MIN_BUILT_FRACTION = 0.05
        const val MIN_STREET_M = 5.0
        const val MAX_STREET_M = 60.0
        private const val MAX_BUILT_FRACTION = 0.95
        private const val HALF = 0.5

        /**
         * Null without buildings. Heights are above ground ([Building.heightM]); holes are subtracted from the area.
         */
        fun of(buildings: List<LocalBuilding>, cellM: Double = DEFAULT_CELL_M): UrbanMorphology? {
            if (buildings.isEmpty()) return null
            val cx = DoubleArray(buildings.size)
            val cy = DoubleArray(buildings.size)
            for ((k, b) in buildings.withIndex()) {
                cx[k] = b.ring.sumOf { it.x } / b.ring.size
                cy[k] = b.ring.sumOf { it.y } / b.ring.size
            }
            val x0 = floor(cx.min() / cellM) * cellM
            val y0 = floor(cy.min() / cellM) * cellM
            val cols = ceil((cx.max() - x0) / cellM).toInt() + 1
            val rows = ceil((cy.max() - y0) / cellM).toInt() + 1
            val area = DoubleArray(cols * rows)
            val areaHeight = DoubleArray(cols * rows)
            val count = IntArray(cols * rows)
            for ((k, b) in buildings.withIndex()) {
                val plan = (ringArea(b.ring) - b.holes.sumOf(::ringArea)).coerceAtLeast(0.0)
                val i = floor((cx[k] - x0) / cellM).toInt()
                val j = floor((cy[k] - y0) / cellM).toInt()
                val c = j * cols + i
                area[c] += plan
                areaHeight[c] += plan * (b.source.heightM - b.source.minHeightM).coerceAtLeast(0.0)
                count[c]++
            }
            return UrbanMorphology(cellM, x0, y0, cols, rows, area, areaHeight, count)
        }

        /** Shoelace area of a ring, m². */
        internal fun ringArea(ring: List<Vec2>): Double {
            var s = 0.0
            for (k in ring.indices) {
                val a = ring[k]
                val b = ring[(k + 1) % ring.size]
                s += a.x * b.y - b.x * a.y
            }
            return abs(s) / 2
        }
    }
}

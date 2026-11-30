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

import kotlin.math.abs

/** Ground samples relative to the cell being filled: offsets (m), DSM height (m), weight. */
internal class GroundSamples {
    var x = DoubleArray(INITIAL)
    var y = DoubleArray(INITIAL)
    var z = DoubleArray(INITIAL)
    var w = DoubleArray(INITIAL)
    var n = 0
        private set

    fun add(dx: Double, dy: Double, h: Double, weight: Double) {
        if (n == x.size) {
            x = x.copyOf(n * 2)
            y = y.copyOf(n * 2)
            z = z.copyOf(n * 2)
            w = w.copyOf(n * 2)
        }
        x[n] = dx
        y[n] = dy
        z[n] = h
        w[n] = weight
        n++
    }

    fun subset(keep: List<Int>): GroundSamples {
        val out = GroundSamples()
        for (i in keep) out.add(x[i], y[i], z[i], w[i])
        return out
    }

    private companion object {
        const val INITIAL = 64
    }
}

/** Weighted least-squares plane z = c0 + c1·x + c2·y by the 3×3 normal equations (Cramer's rule). */
internal object WeightedPlane {
    /** Relative determinant below which the cells are treated as collinear (no plane). */
    private const val DEGENERATE = 1e-9

    fun solve(p: GroundSamples): DoubleArray? {
        if (p.n < 3) return null
        val m = DoubleArray(9)
        val r = DoubleArray(3)
        for (t in 0 until p.n) {
            val v = doubleArrayOf(1.0, p.x[t], p.y[t])
            for (a in 0 until 3) {
                r[a] += p.w[t] * v[a] * p.z[t]
                for (b in 0 until 3) m[a * 3 + b] += p.w[t] * v[a] * v[b]
            }
        }
        val det = det3(m)
        val scale = m[0] * m[4] * m[8]
        val solvable = scale > 0.0 && abs(det) >= DEGENERATE * scale
        return if (solvable) DoubleArray(3) { c -> det3(column(m, c, r)) / det } else null
    }

    /** [m] with column [c] replaced by [r] (Cramer's rule). */
    private fun column(m: DoubleArray, c: Int, r: DoubleArray): DoubleArray {
        val out = m.copyOf()
        for (a in 0 until 3) out[a * 3 + c] = r[a]
        return out
    }

    private fun det3(m: DoubleArray) =
        m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6])
}

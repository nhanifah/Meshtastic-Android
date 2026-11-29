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
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Ground selection and fill for [BareEarthTerrain] on a [BareEarthGrid].
 *
 * 1. Window coverage: the cell's coverage smoothed by the 3×3 tent [¼ ½ ¼]⊗[¼ ½ ¼], i.e. the coverage of a window two
 *    cells wide centred on the cell when coverage is uniform inside cells. A cell at or below
 *    [BareEarthConfig.groundMaxCoverage] is ground.
 * 2. Every other cell with DSM data: ground cells within the first search radius holding enough of them; weighted
 *    least-squares plane z = a + b·dx + c·dy, w = 1/(dx² + dy² + cell²); residuals beyond K·max(1.4826·MAD, floor)
 *    dropped and the plane refitted once; the ground is a (the plane at the cell), clamped to ≤ DSM. With fewer than 3
 *    cells left, or collinear ones, the weighted mean is used instead.
 * 3. σ = weighted RMS residual · √(1 + p/n) (p = 3 plane parameters, 1 for the mean): the scatter of the ground around
 *    the fit plus the fit's own uncertainty, a first-order prediction error.
 */
internal class GroundFill(private val g: BareEarthGrid, private val config: BareEarthConfig) {
    private val ground = BooleanArray(g.nx * g.ny)

    fun run() {
        classify()
        for (j in 0 until g.ny) {
            for (i in 0 until g.nx) {
                val k = g.index(i, j)
                if (g.provenance[k] == null) fill(i, j, k)
            }
        }
    }

    private fun classify() {
        for (j in 0 until g.ny) {
            for (i in 0 until g.nx) {
                val k = g.index(i, j)
                if (g.dsm[k].isNaN()) {
                    g.provenance[k] = GroundProvenance.NO_DATA
                } else if (windowCoverage(i, j) <= config.groundMaxCoverage) {
                    ground[k] = true
                    g.provenance[k] = GroundProvenance.DSM_GROUND
                }
            }
        }
    }

    private fun windowCoverage(i: Int, j: Int): Double {
        var acc = 0.0
        for (dj in -1..1) {
            for (di in -1..1) {
                val w = (if (di == 0) 0.5 else 0.25) * (if (dj == 0) 0.5 else 0.25)
                val ii = (i + di).coerceIn(0, g.nx - 1)
                val jj = (j + dj).coerceIn(0, g.ny - 1)
                acc += w * g.coverage[g.index(ii, jj)]
            }
        }
        return acc
    }

    private fun fill(i: Int, j: Int, k: Int) {
        val pts = neighbours(i, j)
        if (pts == null) {
            g.provenance[k] = GroundProvenance.NO_GROUND_NEARBY
            return
        }
        val first = fit(pts)
        val kept = first.residuals.indices.filter { abs(first.residuals[it]) <= config.outlierK * first.scale }
        val est = if (kept.size < pts.n && kept.size >= MIN_FIT) fit(pts.subset(kept)) else first
        val dsm = g.dsm[k]
        g.clamped[k] = est.value > dsm
        g.lowering[k] = max(0.0, dsm - est.value)
        g.sigma[k] = est.sigma
        g.provenance[k] = if (est.plane) GroundProvenance.PLANE_FIT else GroundProvenance.WEIGHTED_MEAN
    }

    /** Ground cells around (i, j) within the first radius that yields enough of them, or null. */
    private fun neighbours(i: Int, j: Int): GroundSamples? {
        for (r in config.searchRadiiM) {
            val kr = ceil(r / g.cellM).toInt()
            val pts = GroundSamples()
            for (jj in max(0, j - kr)..min(g.ny - 1, j + kr)) {
                for (ii in max(0, i - kr)..min(g.nx - 1, i + kr)) {
                    val dx = (ii - i) * g.cellM
                    val dy = (jj - j) * g.cellM
                    val k = g.index(ii, jj)
                    val r2 = dx * dx + dy * dy
                    if (ground[k] && r2 <= r * r) pts.add(dx, dy, g.dsm[k], 1.0 / (r2 + g.cellM * g.cellM))
                }
            }
            if (pts.n >= config.minGroundCells) return pts
        }
        return null
    }

    private class Estimate(
        val value: Double,
        val sigma: Double,
        val plane: Boolean,
        val residuals: DoubleArray,
        val scale: Double,
    )

    private fun fit(p: GroundSamples): Estimate {
        val plane = WeightedPlane.solve(p)
        val value = plane?.get(0) ?: weightedMean(p)
        val res = DoubleArray(p.n) { p.z[it] - (plane?.let { c -> c[0] + c[1] * p.x[it] + c[2] * p.y[it] } ?: value) }
        var sw = 0.0
        var swr = 0.0
        for (t in 0 until p.n) {
            sw += p.w[t]
            swr += p.w[t] * res[t] * res[t]
        }
        val params = if (plane != null) PLANE_PARAMS else 1
        val sigma = sqrt(swr / sw) * sqrt(1.0 + params.toDouble() / p.n)
        val mad = res.map { abs(it) }.sorted()[p.n / 2]
        return Estimate(value, sigma, plane != null, res, max(MAD_TO_SIGMA * mad, config.minScaleM))
    }

    private fun weightedMean(p: GroundSamples): Double {
        var sw = 0.0
        var swz = 0.0
        for (t in 0 until p.n) {
            sw += p.w[t]
            swz += p.w[t] * p.z[t]
        }
        return swz / sw
    }

    private companion object {
        const val MIN_FIT = 3
        const val PLANE_PARAMS = 3
        const val MAD_TO_SIGMA = 1.4826
    }
}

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
package org.meshtastic.core.rfsim.calib

import kotlinx.serialization.Serializable
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.LocalFrame
import org.meshtastic.core.rfsim.geo.Vec2
import kotlin.math.exp
import kotlin.math.sqrt

/** Options for [ResidualKriging.fit]. */
@Serializable
data class KrigingConfig(
    val family: VariogramFamily = VariogramFamily.EXPONENTIAL,
    val lagBins: Int = 15,
    /** Max lag of the empirical variogram; null = half the largest inter-point distance (Journel & Huijbregts). */
    val maxLagM: Double? = null,
    /** Neighbours used per prediction. */
    val neighbours: Int = 32,
    /** Beyond this distance from the nearest datum the residual decays to 0; null = variogram practical range. */
    val supportRadiusM: Double? = null,
)

/** Residual estimate at a point. */
@Serializable
data class KrigingPrediction(
    val residualDb: Double,
    /** Kriging (estimation) variance, dB². Equals the total sill where there is no support. */
    val varianceDb2: Double,
    val nearestDataM: Double,
    /** True when within the support radius of at least one datum. */
    val supported: Boolean,
)

/**
 * Ordinary kriging of calibration residuals (Cressie 1993, §3.2; covariance form C(h) = sill − γ(h)). The nugget stays
 * on the diagonal only, so the estimate at a sampled location is filtered, not an exact interpolation of noise.
 *
 * Support rule: beyond [supportRadiusM] of the nearest datum the prediction is not extrapolated. A negative
 * (pessimistic) residual decays exponentially to 0 with the variogram range; a positive (optimistic) residual is
 * dropped to 0 at once, so the model never raises coverage where there is no measurement. The variance there is the
 * total sill.
 */
class ResidualKriging
private constructor(
    private val frame: LocalFrame,
    private val points: List<Vec2>,
    private val values: DoubleArray,
    val variogram: VariogramModel,
    val supportRadiusM: Double,
    private val neighbours: Int,
) {
    fun predict(position: LatLon): KrigingPrediction {
        val p = frame.toLocal(position).let { Vec2(it.x, it.y) }
        val nearest = points.indices.map { it to dist(points[it], p) }.sortedBy { it.second }.take(neighbours)
        val dNear = nearest.first().second
        val ok = ordinary(p, nearest.map { it.first })
        return if (dNear <= supportRadiusM) {
            KrigingPrediction(ok.first, ok.second, dNear, true)
        } else {
            val decay = exp(-(dNear - supportRadiusM) / variogram.practicalRangeM)
            val decayed = if (ok.first < 0) ok.first * decay else 0.0
            KrigingPrediction(decayed, variogram.sillDb2, dNear, false)
        }
    }

    /** (estimate, kriging variance) from the OK system [C 1; 1ᵀ 0][λ; μ] = [c₀; 1], σ² = C(0) − λᵀc₀ − μ. */
    private fun ordinary(p: Vec2, idx: List<Int>): Pair<Double, Double> {
        val n = idx.size
        val a = Array(n + 1) { DoubleArray(n + 1) }
        val b = DoubleArray(n + 1)
        for (i in 0 until n) {
            for (j in 0 until n) {
                a[i][j] = if (i == j) variogram.sillDb2 else variogram.covariance(dist(points[idx[i]], points[idx[j]]))
            }
            a[i][n] = 1.0
            a[n][i] = 1.0
            b[i] = variogram.covariance(dist(points[idx[i]], p).coerceAtLeast(MIN_LAG_M))
        }
        b[n] = 1.0
        val sol = Linalg.solve(a, b) ?: return values.average() to variogram.sillDb2
        val est = (0 until n).sumOf { sol[it] * values[idx[it]] }
        val variance = variogram.sillDb2 - (0 until n).sumOf { sol[it] * b[it] } - sol[n]
        return est to variance.coerceIn(0.0, variogram.sillDb2)
    }

    private fun dist(a: Vec2, b: Vec2): Double = (a - b).let { sqrt(it.x * it.x + it.y * it.y) }

    companion object {
        private const val MIN_LAG_M = 1e-6
        private const val MIN_POINTS = 5

        /** Minimum nugget as a fraction of the sill, keeping the system non-singular with co-located samples. */
        private const val MIN_NUGGET_FRACTION = 1e-6

        /**
         * Fits the variogram to residuals at [positions] and returns a predictor; null when there are fewer than 5
         * points, the empirical variogram has < 3 bins or the data have no variance.
         */
        @Suppress("ReturnCount")
        fun fit(
            positions: List<LatLon>,
            residualsDb: DoubleArray,
            config: KrigingConfig = KrigingConfig(),
        ): ResidualKriging? {
            require(positions.size == residualsDb.size) { "size mismatch" }
            if (positions.size < MIN_POINTS) return null
            val frame = SpatialBlocks.frame(positions)
            val pts = positions.map { frame.toLocal(it).let { v -> Vec2(v.x, v.y) } }
            val maxLag = config.maxLagM ?: (maxDistance(pts) / 2)
            val bins = Variogram.empirical(pts, residualsDb, maxLag, config.lagBins)
            val v = Variogram.fit(bins, config.family)?.takeIf { it.sillDb2 > 0 } ?: return null
            val vm = v.copy(nuggetDb2 = v.nuggetDb2.coerceAtLeast(MIN_NUGGET_FRACTION * v.sillDb2))
            val support = config.supportRadiusM ?: vm.practicalRangeM
            return ResidualKriging(frame, pts, residualsDb.copyOf(), vm, support, config.neighbours)
        }

        private fun maxDistance(pts: List<Vec2>): Double {
            var m = 0.0
            for (i in pts.indices) {
                for (j in i + 1 until pts.size) {
                    val d = (pts[i] - pts[j]).let { sqrt(it.x * it.x + it.y * it.y) }
                    if (d > m) m = d
                }
            }
            return m
        }
    }
}

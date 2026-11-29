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
import org.meshtastic.core.rfsim.geo.Vec2
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/** Variogram families (Cressie 1993, Statistics for Spatial Data, §2.3.1). */
@Serializable
enum class VariogramFamily {
    /** γ(h) = c₀ + c₁(1 − e^(−h/a)); practical range 3a. */
    EXPONENTIAL,

    /** γ(h) = c₀ + c₁(1.5 h/a − 0.5 (h/a)³) for h < a, c₀ + c₁ beyond; range a. */
    SPHERICAL,
}

/** A fitted variogram in dB² over metres. γ(0) = 0; [nuggetDb2] is the discontinuity at the origin. */
@Serializable
data class VariogramModel(
    val family: VariogramFamily,
    val nuggetDb2: Double,
    val partialSillDb2: Double,
    val rangeParamM: Double,
) {
    val sillDb2: Double
        get() = nuggetDb2 + partialSillDb2

    /** Distance beyond which residuals are practically uncorrelated (95 % of the sill for the exponential). */
    val practicalRangeM: Double
        get() = if (family == VariogramFamily.EXPONENTIAL) PRACTICAL_FACTOR * rangeParamM else rangeParamM

    /** Correlated part f(h) ∈ [0, 1]. */
    @Suppress("MagicNumber")
    fun shape(hM: Double): Double {
        val r = hM / rangeParamM
        return when (family) {
            VariogramFamily.EXPONENTIAL -> 1 - exp(-r)
            VariogramFamily.SPHERICAL -> if (r >= 1) 1.0 else 1.5 * r - 0.5 * r * r * r
        }
    }

    fun gamma(hM: Double): Double = if (hM <= 0) 0.0 else nuggetDb2 + partialSillDb2 * shape(hM)

    /** Covariance C(h) = sill − γ(h); C(0) = sill. */
    fun covariance(hM: Double): Double = sillDb2 - gamma(hM)

    private companion object {
        const val PRACTICAL_FACTOR = 3.0
    }
}

/** One empirical semivariogram bin. */
@Serializable data class SemivarianceBin(val lagM: Double, val gammaDb2: Double, val pairs: Int)

/** Empirical semivariogram (Matheron estimator) and weighted least-squares fitting. */
object Variogram {
    private const val RANGE_GRID = 60
    private const val MAX_PAIRS = 400_000

    /**
     * γ̂(h) = Σ (z_i − z_j)² / (2 N(h)) over pairs in each of [bins] equal lag bins up to [maxLagM] (Matheron 1962;
     * Cressie 1993 eq. 2.4.2). Above [MAX_PAIRS] pairs a deterministic stride subsample is used.
     */
    fun empirical(points: List<Vec2>, values: DoubleArray, maxLagM: Double, bins: Int): List<SemivarianceBin> {
        val n = points.size
        val sum = DoubleArray(bins)
        val lag = DoubleArray(bins)
        val count = IntArray(bins)
        val total = n.toLong() * (n - 1) / 2
        val stride = if (total > MAX_PAIRS) (total / MAX_PAIRS + 1) else 1L
        var pairIndex = 0L
        for (i in 0 until n) {
            for (j in i + 1 until n) {
                val keep = pairIndex++ % stride == 0L
                val d = (points[i] - points[j]).let { sqrt(it.x * it.x + it.y * it.y) }
                if (!keep || d >= maxLagM) continue
                val b = (d / maxLagM * bins).toInt().coerceIn(0, bins - 1)
                val diff = values[i] - values[j]
                sum[b] += diff * diff / 2
                lag[b] += d
                count[b]++
            }
        }
        return (0 until bins)
            .filter { count[it] > 0 }
            .map { SemivarianceBin(lag[it] / count[it], sum[it] / count[it], count[it]) }
    }

    /**
     * Fits nugget and partial sill by non-negative weighted least squares (weights N(h), Cressie 1985, Math. Geol.
     * 17:563 simplified to pair counts) for each range on a log grid, keeping the best. Returns null with < 3 bins.
     */
    fun fit(bins: List<SemivarianceBin>, family: VariogramFamily): VariogramModel? {
        if (bins.size < MIN_BINS) return null
        val minLag = bins.minOf { it.lagM }.coerceAtLeast(1.0)
        val maxLag = bins.maxOf { it.lagM }
        var best: VariogramModel? = null
        var bestSse = Double.POSITIVE_INFINITY
        for (g in 0 until RANGE_GRID) {
            val a = exp(ln(minLag / 2) + (ln(2 * maxLag) - ln(minLag / 2)) * g / (RANGE_GRID - 1))
            val probe = VariogramModel(family, 0.0, 1.0, a)
            val (c0, c1) = nnls2(bins, DoubleArray(bins.size) { probe.shape(bins[it].lagM) })
            val m = VariogramModel(family, c0, c1, a)
            val sse = bins.sumOf { b -> b.pairs * (b.gammaDb2 - m.gamma(b.lagM)).let { it * it } }
            if (sse < bestSse) {
                bestSse = sse
                best = m
            }
        }
        return best
    }

    /** min Σ N (γ − c₀ − c₁ f)² with c₀, c₁ ≥ 0, solved exactly by enumerating the active sets of two variables. */
    private fun nnls2(bins: List<SemivarianceBin>, f: DoubleArray): Pair<Double, Double> {
        var sw = 0.0
        var sf = 0.0
        var sff = 0.0
        var sy = 0.0
        var sfy = 0.0
        bins.forEachIndexed { i, b ->
            sw += b.pairs
            sf += b.pairs * f[i]
            sff += b.pairs * f[i] * f[i]
            sy += b.pairs * b.gammaDb2
            sfy += b.pairs * f[i] * b.gammaDb2
        }
        val det = sw * sff - sf * sf
        val c1Full = if (det != 0.0) (sw * sfy - sf * sy) / det else -1.0
        val c0Full = if (det != 0.0) (sy - c1Full * sf) / sw else -1.0
        if (c0Full >= 0 && c1Full >= 0) return c0Full to c1Full
        val c1Only = if (sff > 0) (sfy / sff).coerceAtLeast(0.0) else 0.0
        val c0Only = (sy / sw).coerceAtLeast(0.0)
        val sseC1 = bins.indices.sumOf { bins[it].pairs * (bins[it].gammaDb2 - c1Only * f[it]).let { d -> d * d } }
        val sseC0 = bins.sumOf { it.pairs * (it.gammaDb2 - c0Only).let { d -> d * d } }
        return if (sseC1 <= sseC0) 0.0 to c1Only else c0Only to 0.0
    }

    private const val MIN_BINS = 3
}

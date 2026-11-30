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
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Loss functions for the RSSI residual regression, on standardized residuals r = e / σ.
 *
 * Tuning constants give 95 % asymptotic efficiency under Gaussian errors (Huber 1981, Robust Statistics; Holland &
 * Welsch 1977, "Robust regression using iteratively reweighted least-squares", Commun. Stat. A6(9)): Huber k = 1.345,
 * Tukey bisquare c = 4.685.
 */
@Suppress("MagicNumber")
@Serializable
enum class RobustLoss(val tuning: Double) {
    /** Ordinary least squares, for comparison only (no outlier resistance). */
    SQUARED(Double.POSITIVE_INFINITY),
    HUBER(1.345),

    /** Redescending: residuals beyond c get zero weight. Started from a Huber fit because it is non-convex. */
    TUKEY(4.685),
    ;

    /** IRLS weight ψ(r)/r. */
    fun weight(r: Double): Double = when (this) {
        SQUARED -> 1.0
        HUBER -> if (abs(r) <= tuning) 1.0 else tuning / abs(r)
        TUKEY -> if (abs(r) >= tuning) 0.0 else (1 - (r / tuning) * (r / tuning)).let { it * it }
    }

    /** ρ(r), the loss itself. */
    fun rho(r: Double): Double = when (this) {
        SQUARED -> r * r / 2

        HUBER -> if (abs(r) <= tuning) r * r / 2 else tuning * abs(r) - tuning * tuning / 2

        TUKEY -> {
            val c2 = tuning * tuning / 6
            if (abs(r) >= tuning) c2 else c2 * (1 - (1 - (r / tuning) * (r / tuning)).let { it * it * it })
        }
    }

    /** ψ(r) = dρ/dr. */
    fun psi(r: Double): Double = r * weight(r)
}

/** Order statistics and robust scale helpers. */
object RobustStats {
    /** Consistency factor making MAD estimate σ under a normal distribution (1 / Φ⁻¹(0.75)). */
    const val MAD_TO_SIGMA = 1.482602218505602
    private const val MEDIAN = 0.5

    /** Linear-interpolated quantile, Hyndman & Fan (1996) type 7 (the R / NumPy default). [q] in 0..1. */
    fun quantile(values: DoubleArray, q: Double): Double {
        require(values.isNotEmpty()) { "quantile of empty array" }
        val s = values.sortedArray()
        val h = (s.size - 1) * q.coerceIn(0.0, 1.0)
        val lo = h.toInt()
        val hi = (lo + 1).coerceAtMost(s.size - 1)
        return s[lo] + (h - lo) * (s[hi] - s[lo])
    }

    fun median(values: DoubleArray): Double = quantile(values, MEDIAN)

    /** Normalized median absolute deviation: σ̂ = 1.4826 · median(|x − median(x)|). */
    fun madSigma(values: DoubleArray): Double {
        if (values.isEmpty()) return Double.NaN
        val m = median(values)
        return MAD_TO_SIGMA * median(DoubleArray(values.size) { abs(values[it] - m) })
    }

    fun sigmoid(z: Double): Double = if (z >= 0) 1 / (1 + exp(-z)) else exp(z).let { it / (1 + it) }

    /**
     * Standard normal CDF Φ(z) via the complementary error function, Numerical Recipes 3rd ed. §6.2.2 (erfc Chebyshev
     * fit, fractional error < 1.2e-7).
     */
    @Suppress("MagicNumber")
    fun normalCdf(z: Double): Double {
        val x = -z / sqrt(2.0)
        val t = 1 / (1 + 0.5 * abs(x))
        // Horner form of the NR coefficients, highest order first.
        val c =
            doubleArrayOf(
                0.17087277,
                -0.82215223,
                1.48851587,
                -1.13520398,
                0.27886807,
                -0.18628806,
                0.09678418,
                0.37409196,
                1.00002368,
                -1.26551223,
            )
        val poly = -x * x + c.fold(0.0) { acc, ck -> acc * t + ck }
        val erfcAbs = t * exp(poly)
        val erfc = if (x >= 0) erfcAbs else 2 - erfcAbs
        return 0.5 * erfc
    }

    /** Standard normal density φ(z). */
    fun normalPdf(z: Double): Double = exp(-z * z / 2) / sqrt(2 * kotlin.math.PI)

    /** ln Φ(z), using the asymptotic Mills-ratio expansion in the far left tail where Φ underflows. */
    @Suppress("MagicNumber")
    fun logNormalCdf(z: Double): Double = if (z > -8) {
        ln(normalCdf(z).coerceAtLeast(Double.MIN_VALUE))
    } else {
        // Φ(z) ≈ φ(z)/|z| · (1 − 1/z² + 3/z⁴) for z → −∞ (Abramowitz & Stegun 26.2.12).
        val z2 = z * z
        -z2 / 2 - ln(-z) - 0.5 * ln(2 * kotlin.math.PI) + ln(1 - 1 / z2 + 3 / (z2 * z2))
    }
}

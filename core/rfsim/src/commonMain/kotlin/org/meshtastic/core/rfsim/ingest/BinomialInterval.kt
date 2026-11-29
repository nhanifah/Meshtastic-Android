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
package org.meshtastic.core.rfsim.ingest

import kotlin.math.sqrt

/** A two-sided interval on a proportion. */
data class ProportionInterval(val low: Double, val high: Double)

/** Binomial-proportion intervals and the autocorrelation-adjusted sample size used by [PdrCalculator]. */
object BinomialInterval {
    /** Two-sided 95 % standard-normal quantile. */
    const val Z95 = 1.959963984540054

    /**
     * Wilson score interval (Wilson 1927, JASA 22:209; Newcombe 1998, Stat. Med. 17:857, method 3) for proportion [p]
     * observed over [n] trials, n may be fractional (an effective sample size): centre = (p + z²/2n) / (1 + z²/n),
     * half-width = z/(1 + z²/n) · √(p(1−p)/n + z²/4n²). Null for n ≤ 0.
     */
    fun wilson(p: Double, n: Double, z: Double = Z95): ProportionInterval? {
        if (n <= 0.0) return null
        val z2 = z * z
        val denominator = 1.0 + z2 / n
        val centre = (p + z2 / (2.0 * n)) / denominator
        val half = z / denominator * sqrt(p * (1.0 - p) / n + z2 / (FOUR * n * n))
        return ProportionInterval(maxOf(0.0, centre - half), minOf(1.0, centre + half))
    }

    /**
     * Lag-1 autocorrelation of a 0/1 outcome series, given as the per-pair lag-1 covariance over the variance: r₁ =
     * [Σ (xᵢ − x̄)(xᵢ₊₁ − x̄) / m] / [Σ (xᵢ − x̄)² / n], over the m adjacent pairs [pairs] (consecutive sequence
     * numbers of one run). Null when the series is constant or has no adjacent pair.
     */
    fun lag1(values: List<Double>, pairs: List<Pair<Int, Int>>): Double? {
        if (values.isEmpty() || pairs.isEmpty()) return null
        val mean = values.average()
        val variance = values.sumOf { (it - mean) * (it - mean) } / values.size
        val covariance = pairs.sumOf { (i, j) -> (values[i] - mean) * (values[j] - mean) } / pairs.size
        return if (variance == 0.0) null else covariance / variance
    }

    /**
     * Effective sample size of an AR(1)-correlated series, n_eff = n (1 − ρ) / (1 + ρ) (Wilks 2011, Statistical Methods
     * in the Atmospheric Sciences, 3rd ed., eq. 5.12). ρ is clamped to [0, [MAX_RHO]]: negative autocorrelation would
     * claim more information than independent trials, which is not used (conservative).
     */
    fun effectiveSampleSize(n: Int, rho: Double?): Double {
        val r = (rho ?: 0.0).coerceIn(0.0, MAX_RHO)
        return n * (1.0 - r) / (1.0 + r)
    }

    const val MAX_RHO = 0.999
    private const val FOUR = 4.0
}

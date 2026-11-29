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

package org.meshtastic.core.rfsim.prop

import org.meshtastic.core.rfsim.model.SPEED_OF_LIGHT
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sqrt

/** ITU-R P.525-4: free-space basic transmission loss. */
object P525 {
    fun wavelengthM(frequencyMHz: Double): Double = SPEED_OF_LIGHT / (frequencyMHz * 1e6)

    /**
     * Lbf = 20·log10(4π·d/λ) dB (P.525-4 §2.2, equivalently 32.45 + 20 log f[MHz] + 20 log d[km]), d the 3D path length
     * in meters. Far-field only (d ≫ λ); returns 0 for d ≤ 0.
     */
    fun fsplDb(distanceM: Double, frequencyMHz: Double): Double =
        if (distanceM <= 0.0) 0.0 else 20.0 * log10(4.0 * PI * distanceM / wavelengthM(frequencyMHz))
}

/** ITU-R P.526-15 single knife-edge diffraction and Fresnel-zone geometry. */
object P526 {
    /**
     * Knife-edge loss J(v), dB, P.526-15 §4.1 eq. (31): 6.9 + 20·log10(√((v − 0.1)² + 1) + v − 0.1) for v > −0.78,
     * else 0. Approximates the exact Fresnel-integral loss to ~0.1 dB (exact J(0) = 6.02 dB; eq. 31 gives 6.03).
     */
    fun knifeEdgeDb(v: Double): Double =
        if (v <= -0.78) 0.0 else 6.9 + 20.0 * log10(sqrt((v - 0.1) * (v - 0.1) + 1.0) + v - 0.1)

    /** First Fresnel-zone radius F1 = √(λ·d1·d2/(d1 + d2)), meters (P.526-15 §2, eq. 2 with n = 1). */
    fun fresnelRadiusM(wavelengthM: Double, d1M: Double, d2M: Double): Double =
        if (d1M <= 0.0 || d2M <= 0.0) 0.0 else sqrt(wavelengthM * d1M * d2M / (d1M + d2M))

    /**
     * Fresnel–Kirchhoff parameter v = h·√(2/λ·(1/d1 + 1/d2)) (P.526-15 §4.1 eq. 26), h the height of the edge above the
     * direct ray (negative = below, i.e. clearance), meters. Equals −√2·(clearance/F1).
     */
    fun fresnelKirchhoffV(hM: Double, wavelengthM: Double, d1M: Double, d2M: Double): Double =
        hM * sqrt(2.0 / wavelengthM * (1.0 / d1M + 1.0 / d2M))

    /**
     * Bullington's empirical correction for the number of edges implied by the knife-edge loss (P.526-15 §4.5.1,
     * identical in P.452-17 §4.2.1): Lb = Luc + [1 − exp(−Luc/6)]·(10 + 0.02·d), d in km.
     */
    fun bullingtonCorrectionDb(luc: Double, distanceKm: Double): Double =
        luc + (1.0 - exp(-luc / 6.0)) * (10.0 + 0.02 * distanceKm)
}

/** Standard normal inverse CDF (Acklam's rational approximation, |relative error| < 1.15e-9). */
object NormalDist {
    private val A = doubleArrayOf(-39.69683028665376, 220.9460984245205, -275.9285104469687, 138.3577518672690)
    private val A2 = doubleArrayOf(-30.66479806614716, 2.506628277459239)
    private val B = doubleArrayOf(-54.47609879822406, 161.5858368580409, -155.6989798598866, 66.80131188771972)
    private val B2 = -13.28068155288572
    private val C =
        doubleArrayOf(-7.784894002430293e-03, -3.223964580411365e-01, -2.400758277161838, -2.549732539343734)
    private val C2 = doubleArrayOf(4.374664141464968, 2.938163982698783)
    private val D = doubleArrayOf(7.784695709041462e-03, 3.224671290700398e-01, 2.445134137142996, 3.754408661907416)
    private const val P_LOW = 0.02425

    /** z such that Φ(z) = p, 0 < p < 1. */
    fun inverseCdf(p: Double): Double {
        require(p > 0.0 && p < 1.0) { "p must be in (0, 1): $p" }
        return when {
            p < P_LOW -> tail(sqrt(-2.0 * kotlin.math.ln(p)))

            p > 1.0 - P_LOW -> -tail(sqrt(-2.0 * kotlin.math.ln(1.0 - p)))

            else -> {
                val q = p - 0.5
                val r = q * q
                val num = ((((A[0] * r + A[1]) * r + A[2]) * r + A[3]) * r + A2[0]) * r + A2[1]
                val den = ((((B[0] * r + B[1]) * r + B[2]) * r + B[3]) * r + B2) * r + 1.0
                num * q / den
            }
        }
    }

    private fun tail(q: Double): Double {
        val num = ((((C[0] * q + C[1]) * q + C[2]) * q + C[3]) * q + C2[0]) * q + C2[1]
        val den = (((D[0] * q + D[1]) * q + D[2]) * q + D[3]) * q + 1.0
        return num / den
    }
}

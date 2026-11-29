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

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max

/**
 * The joint objective over z = (θ_free…, a, b):
 *
 *     L(z) = w_rssi · Σ w_i ρ_H((m_i − phys_i − c_i(θ)) / σ)
 *          + w_pdr  · Σ w_j BCE(y_j, sigmoid(a + b·(sinr_j + c_j(θ))))
 *          + w_rssi · Σ_missed −ln Φ((S_j − phys_j − c_j(θ)) / σ)        (only when censoring is defensible)
 *          + w_prior · Σ ½((θ_k − μ_k) / sd_k)²
 *
 * c(θ) is the RSSI correction; it enters the SINR one-for-one (a dB change of signal power is the same dB change of
 * SINR when noise + interference are unchanged).
 */
internal class JointObjective(
    private val rssi: List<CalibrationSample>,
    private val labels: List<CalibrationSample>,
    private val censored: List<CalibrationSample>,
    private val all: List<CalibrationTerm>,
    private val free: List<CalibrationTerm>,
    private val sigmaDb: Double,
    private val config: JointConfig,
) {
    val size: Int
        get() = free.size + 2

    private fun correction(s: CalibrationSample, z: DoubleArray): Double {
        var c = 0.0
        for (t in all) {
            val x = t.regressor(s) ?: continue
            val k = free.indexOf(t)
            c += x * ((if (k >= 0) z[k] else t.priorMean) - t.baseline)
        }
        return c
    }

    fun value(z: DoubleArray): Double {
        val huber = RobustLoss.HUBER
        var l = 0.0
        for (s in rssi) {
            val r = (s.measured - s.physicsRssiDbm - correction(s, z)) / sigmaDb
            l += config.wRssi * s.weight * huber.rho(r)
        }
        val a = z[free.size]
        val b = z[free.size + 1]
        for (s in labels) {
            val q = RobustStats.sigmoid(a + b * (s.sinr + correction(s, z))).coerceIn(P_EPS, 1 - P_EPS)
            l -= config.wPdr * s.weight * (if (s.received == true) ln(q) else ln(1 - q))
        }
        for (s in censored) {
            val u = (s.features.getValue(FeatureKeys.SENSITIVITY_DBM) - s.physicsRssiDbm - correction(s, z)) / sigmaDb
            l -= config.wRssi * s.weight * RobustStats.logNormalCdf(u)
        }
        for ((k, t) in free.withIndex()) l += config.wPrior * ((z[k] - t.priorMean) / t.priorSd).let { it * it } / 2
        return l
    }

    /** Analytic gradient. */
    fun gradient(z: DoubleArray): DoubleArray {
        val g = DoubleArray(size)
        val nf = free.size
        val a = z[nf]
        val b = z[nf + 1]
        for (s in rssi) {
            val r = (s.measured - s.physicsRssiDbm - correction(s, z)) / sigmaDb
            val f = -config.wRssi * s.weight * RobustLoss.HUBER.psi(r) / sigmaDb
            for (k in 0 until nf) g[k] += f * (free[k].regressor(s) ?: 0.0)
        }
        for (s in labels) {
            val snr = s.sinr + correction(s, z)
            val d = config.wPdr * s.weight * (RobustStats.sigmoid(a + b * snr) - (if (s.received == true) 1.0 else 0.0))
            g[nf] += d
            g[nf + 1] += d * snr
            for (k in 0 until nf) g[k] += d * b * (free[k].regressor(s) ?: 0.0)
        }
        for (s in censored) {
            val u = (s.features.getValue(FeatureKeys.SENSITIVITY_DBM) - s.physicsRssiDbm - correction(s, z)) / sigmaDb
            // d(−ln Φ(u))/dθ = −(φ/Φ)(u) · du/dθ, du/dθ = −x/σ.
            val f = config.wRssi * s.weight * millsRatio(u) / sigmaDb
            for (k in 0 until nf) g[k] += f * (free[k].regressor(s) ?: 0.0)
        }
        for ((k, t) in free.withIndex()) g[k] += config.wPrior * (z[k] - t.priorMean) / (t.priorSd * t.priorSd)
        return g
    }

    /** Symmetrized central-difference Hessian of the analytic gradient. */
    fun hessian(z: DoubleArray): Array<DoubleArray> {
        val n = size
        val h = Linalg.zeros(n)
        for (j in 0 until n) {
            val step = FD_STEP * max(1.0, abs(z[j]))
            val zp = z.copyOf().also { it[j] += step }
            val zm = z.copyOf().also { it[j] -= step }
            val gp = gradient(zp)
            val gm = gradient(zm)
            for (i in 0 until n) h[i][j] = (gp[i] - gm[i]) / (2 * step)
        }
        for (i in 0 until n) {
            for (j in i + 1 until n) {
                val m = (h[i][j] + h[j][i]) / 2
                h[i][j] = m
                h[j][i] = m
            }
        }
        return h
    }

    /** φ(u)/Φ(u), stable in the left tail (asymptotic series, Abramowitz & Stegun 26.2.12). */
    @Suppress("MagicNumber")
    private fun millsRatio(u: Double): Double = if (u > MILLS_SWITCH) {
        RobustStats.normalPdf(u) / RobustStats.normalCdf(u)
    } else {
        val u2 = u * u
        -u / (1 - 1 / u2 + 3 / (u2 * u2))
    }

    private companion object {
        const val P_EPS = 1e-15
        const val FD_STEP = 1e-5
        const val MILLS_SWITCH = -8.0
    }
}

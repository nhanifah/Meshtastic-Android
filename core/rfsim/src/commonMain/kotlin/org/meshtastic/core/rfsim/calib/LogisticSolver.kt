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

internal class LogisticFit(val beta: DoubleArray, val covariance: Array<DoubleArray>, val iterations: Int)

/**
 * Penalized logistic regression by Newton–Raphson (IRLS; Hastie, Tibshirani & Friedman, The Elements of Statistical
 * Learning, 2nd ed., §4.4.1) with step halving on the penalized log-likelihood. Covariance is the inverse penalized
 * Fisher information at the optimum.
 */
internal object LogisticSolver {
    private const val MAX_ITER = 100
    private const val TOL = 1e-9
    private const val MAX_HALVINGS = 30
    private const val P_EPS = 1e-15

    fun fit(x: Array<DoubleArray>, y: DoubleArray, w: DoubleArray, penalty: DoubleArray): LogisticFit {
        val p = penalty.size
        var beta = DoubleArray(p)
        var obj = objective(x, y, w, penalty, beta)
        var iter = 0
        var converged = false
        while (iter < MAX_ITER && !converged) {
            iter++
            val (h, g) = hessianAndGradient(x, y, w, penalty, beta)
            val step = Linalg.solve(h, g) ?: break
            var t = 1.0
            var next = DoubleArray(p) { beta[it] + step[it] }
            var nextObj = objective(x, y, w, penalty, next)
            var halvings = 0
            while (nextObj > obj && halvings < MAX_HALVINGS) {
                t /= 2
                next = DoubleArray(p) { beta[it] + t * step[it] }
                nextObj = objective(x, y, w, penalty, next)
                halvings++
            }
            val delta = next.indices.maxOf { abs(next[it] - beta[it]) }
            beta = next
            obj = nextObj
            converged = delta < TOL
        }
        val h = hessianAndGradient(x, y, w, penalty, beta).first
        val cov = Linalg.inverse(h) ?: Array(p) { DoubleArray(p) { Double.NaN } }
        return LogisticFit(beta, cov, iter)
    }

    /** Negative penalized log-likelihood. */
    fun objective(
        x: Array<DoubleArray>,
        y: DoubleArray,
        w: DoubleArray,
        penalty: DoubleArray,
        beta: DoubleArray,
    ): Double {
        var s = 0.0
        for (i in y.indices) {
            val q = RobustStats.sigmoid(Linalg.dot(x[i], beta)).coerceIn(P_EPS, 1 - P_EPS)
            s -= w[i] * (y[i] * ln(q) + (1 - y[i]) * ln(1 - q))
        }
        for (k in beta.indices) s += penalty[k] * beta[k] * beta[k] / 2
        return s
    }

    private fun hessianAndGradient(
        x: Array<DoubleArray>,
        y: DoubleArray,
        w: DoubleArray,
        penalty: DoubleArray,
        beta: DoubleArray,
    ): Pair<Array<DoubleArray>, DoubleArray> {
        val p = beta.size
        val h = Linalg.zeros(p)
        val g = DoubleArray(p)
        for (i in y.indices) {
            val xi = x[i]
            val q = RobustStats.sigmoid(Linalg.dot(xi, beta))
            val r = w[i] * (y[i] - q)
            val v = w[i] * q * (1 - q)
            for (j in 0 until p) {
                g[j] += r * xi[j]
                for (k in 0 until p) h[j][k] += v * xi[j] * xi[k]
            }
        }
        for (k in 0 until p) {
            h[k][k] += penalty[k]
            g[k] -= penalty[k] * beta[k]
        }
        return h to g
    }
}

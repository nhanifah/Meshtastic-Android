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

/** y ≈ X·θ with sample weights, Gaussian prior N(priorMean, priorSd²) and box [lower, upper]. */
internal class RobustProblem(
    val x: Array<DoubleArray>,
    val y: DoubleArray,
    val w: DoubleArray,
    val priorMean: DoubleArray,
    val priorSd: DoubleArray,
    val lower: DoubleArray,
    val upper: DoubleArray,
) {
    val p: Int
        get() = priorMean.size
}

internal class RobustSolution(
    val theta: DoubleArray,
    val covariance: Array<DoubleArray>,
    val sigma: Double,
    val iterations: Int,
    val atBound: BooleanArray,
)

/** IRLS M-estimation with MAD scale, ridge-to-prior and active-set box projection. */
internal object RobustRegression {
    fun solve(problem: RobustProblem, config: RssiCalibrationConfig): RobustSolution {
        if (config.loss == RobustLoss.TUKEY) {
            // Bisquare is non-convex: start from the convex Huber solution (Maronna et al. 2006, §4.4).
            val start = run(problem, config.copy(loss = RobustLoss.HUBER), problem.priorMean.copyOf())
            return run(problem, config, start.theta)
        }
        return run(problem, config, problem.priorMean.copyOf())
    }

    private fun run(problem: RobustProblem, config: RssiCalibrationConfig, start: DoubleArray): RobustSolution {
        var theta = start
        var sigma = scale(problem, theta, config)
        var normal = Linalg.zeros(problem.p)
        var iterations = 0
        var atBound = BooleanArray(problem.p)
        while (iterations < config.maxIterations) {
            iterations++
            val (a, b) = normalEquations(problem, theta, sigma, config.loss)
            normal = a
            val (next, bound) = boxSolve(a, b, problem.lower, problem.upper)
            atBound = bound
            val delta = next.indices.maxOfOrNull { abs(next[it] - theta[it]) } ?: 0.0
            theta = next
            sigma = scale(problem, theta, config)
            if (delta < config.toleranceDb) break
        }
        if (problem.p > 0) normal = normalEquations(problem, theta, sigma, config.loss).first
        val cov = if (problem.p == 0) emptyArray() else Linalg.inverse(normal) ?: diagonalPrior(problem)
        return RobustSolution(theta, cov, sigma, iterations, atBound)
    }

    private fun scale(problem: RobustProblem, theta: DoubleArray, config: RssiCalibrationConfig): Double {
        if (problem.y.isEmpty()) return config.sigmaFloorDb
        val r = DoubleArray(problem.y.size) { problem.y[it] - Linalg.dot(problem.x[it], theta) }
        return RobustStats.madSigma(r).coerceAtLeast(config.sigmaFloorDb)
    }

    private fun normalEquations(
        problem: RobustProblem,
        theta: DoubleArray,
        sigma: Double,
        loss: RobustLoss,
    ): Pair<Array<DoubleArray>, DoubleArray> {
        val p = problem.p
        val a = Linalg.zeros(p)
        val b = DoubleArray(p)
        val s2 = sigma * sigma
        for (i in problem.y.indices) {
            val xi = problem.x[i]
            val r = (problem.y[i] - Linalg.dot(xi, theta)) / sigma
            val wi = problem.w[i] * loss.weight(r) / s2
            if (wi == 0.0) continue
            for (j in 0 until p) {
                b[j] += wi * xi[j] * problem.y[i]
                for (k in 0 until p) a[j][k] += wi * xi[j] * xi[k]
            }
        }
        for (j in 0 until p) {
            val prec = 1 / (problem.priorSd[j] * problem.priorSd[j])
            a[j][j] += prec
            b[j] += prec * problem.priorMean[j]
        }
        return a to b
    }

    /**
     * Minimizes ½θᵀAθ − bᵀθ over the box by an active-set iteration: solve on the free set, pin violators to the
     * violated bound, repeat; then release pinned variables whose gradient points back inside (Lawson & Hanson 1974,
     * Solving Least Squares Problems, ch. 23, specialised to box constraints).
     */
    fun boxSolve(
        a: Array<DoubleArray>,
        b: DoubleArray,
        lo: DoubleArray,
        hi: DoubleArray,
    ): Pair<DoubleArray, BooleanArray> {
        val p = b.size
        val theta = DoubleArray(p)
        val pinned = BooleanArray(p)
        repeat(2 * p + 1) {
            val free = (0 until p).filter { k -> !pinned[k] }
            val sub = Array(free.size) { i -> DoubleArray(free.size) { j -> a[free[i]][free[j]] } }
            val rhs =
                DoubleArray(free.size) { i ->
                    b[free[i]] - (0 until p).filter { pinned[it] }.sumOf { a[free[i]][it] * theta[it] }
                }
            val sol = if (free.isEmpty()) DoubleArray(0) else Linalg.solve(sub, rhs) ?: DoubleArray(free.size)
            var changed = false
            free.forEachIndexed { i, k ->
                theta[k] = sol[i]
                if (theta[k] < lo[k] || theta[k] > hi[k]) {
                    theta[k] = theta[k].coerceIn(lo[k], hi[k])
                    pinned[k] = true
                    changed = true
                }
            }
            if (!changed) {
                // KKT: release a pinned variable whose descent direction points into the box.
                val release =
                    (0 until p).firstOrNull { k ->
                        val g = descent(a, b, theta, k)
                        pinned[k] && ((theta[k] <= lo[k] && g > 0) || (theta[k] >= hi[k] && g < 0))
                    } ?: return theta to pinned
                pinned[release] = false
            }
        }
        return theta to pinned
    }

    /** ∂/∂θ_k of ½θᵀAθ − bᵀθ, negated (positive = objective decreases when θ_k increases). */
    private fun descent(a: Array<DoubleArray>, b: DoubleArray, theta: DoubleArray, k: Int): Double =
        -(Linalg.dot(a[k], theta) - b[k])

    private fun diagonalPrior(problem: RobustProblem): Array<DoubleArray> = Array(problem.p) { i ->
        DoubleArray(problem.p) { j -> if (i == j) problem.priorSd[i] * problem.priorSd[i] else 0.0 }
    }
}

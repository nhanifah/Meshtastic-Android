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

/**
 * Small dense linear algebra for the calibration (systems of a few to a few dozen unknowns). LU with partial pivoting
 * (Golub & Van Loan, Matrix Computations, 4th ed., Alg. 3.4.1).
 */
internal object Linalg {
    private const val SINGULAR_EPS = 1e-12

    /** Solves A·x = b; returns null when A is numerically singular. A and b are not modified. */
    fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val n = b.size
        val m = Array(n) { a[it].copyOf() }
        val x = b.copyOf()
        val scale = m.maxOf { row -> row.maxOf { abs(it) } }.coerceAtLeast(1.0)
        for (k in 0 until n) {
            var p = k
            for (i in k + 1 until n) if (abs(m[i][k]) > abs(m[p][k])) p = i
            if (abs(m[p][k]) < SINGULAR_EPS * scale) return null
            if (p != k) {
                val t = m[p]
                m[p] = m[k]
                m[k] = t
                val tb = x[p]
                x[p] = x[k]
                x[k] = tb
            }
            for (i in k + 1 until n) {
                val f = m[i][k] / m[k][k]
                if (f != 0.0) {
                    for (j in k until n) m[i][j] -= f * m[k][j]
                    x[i] -= f * x[k]
                }
            }
        }
        for (i in n - 1 downTo 0) {
            var s = x[i]
            for (j in i + 1 until n) s -= m[i][j] * x[j]
            x[i] = s / m[i][i]
        }
        return x
    }

    /** Inverse via n solves; null when singular. */
    fun inverse(a: Array<DoubleArray>): Array<DoubleArray>? {
        val n = a.size
        val cols = (0 until n).map { j -> solve(a, DoubleArray(n) { if (it == j) 1.0 else 0.0 }) ?: return null }
        return Array(n) { i -> DoubleArray(n) { j -> cols[j][i] } }
    }

    fun zeros(n: Int): Array<DoubleArray> = Array(n) { DoubleArray(n) }

    fun dot(a: DoubleArray, b: DoubleArray): Double {
        var s = 0.0
        for (i in a.indices) s += a[i] * b[i]
        return s
    }
}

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

package org.meshtastic.core.rfsim.antenna

import kotlin.math.max
import kotlin.math.min

/**
 * Full azimuth × elevation table with bilinear interpolation (azimuth wraps through ±180°, elevation is clamped to the
 * measured range). Side and back lobes are kept exactly as measured.
 */
class GridPattern(grid: PatternGrid, offsetDb: Double) : LocalPattern {
    private val az: DoubleArray
    private val el: DoubleArray = grid.elevationsDeg.sorted().toDoubleArray()
    private val g: DoubleArray

    init {
        val azOrder = grid.azimuthsDeg.indices.sortedBy { wrap180(grid.azimuthsDeg[it]) }
        val elOrder = grid.elevationsDeg.indices.sortedBy { grid.elevationsDeg[it] }
        az = DoubleArray(azOrder.size) { wrap180(grid.azimuthsDeg[azOrder[it]]) }
        require(az.distinct().size == az.size) { "grid azimuths must be unique after wrapping to [-180, 180)" }
        val nAz = grid.azimuthsDeg.size
        g = DoubleArray(grid.gainDb.size)
        for (i in elOrder.indices) {
            for (j in azOrder.indices) g[i * nAz + j] = grid.gainDb[elOrder[i] * nAz + azOrder[j]] + offsetDb
        }
    }

    override fun gainDbi(azimuthDeg: Double, elevationDeg: Double): Double {
        val n = az.size
        val a = wrap180(azimuthDeg)
        // Azimuth bracket with wrap: j0 is the last sample ≤ a (or the last sample, wrapping).
        var j1 = 0
        while (j1 < n && az[j1] <= a) j1++
        val j0 = if (j1 == 0) n - 1 else j1 - 1
        val jj1 = if (j1 == n) 0 else j1
        val a0 = az[j0]
        var span = az[jj1] - a0
        if (span <= 0.0) span += 360.0
        var da = a - a0
        if (da < 0.0) da += 360.0
        val fa = if (n == 1) 0.0 else (da / span).coerceIn(0.0, 1.0)
        val e = elevationDeg.coerceIn(el.first(), el.last())
        var i1 = 1
        while (i1 < el.size - 1 && el[i1] < e) i1++
        val i0 = max(0, i1 - 1)
        val iTop = min(i1, el.size - 1)
        val fe = if (iTop == i0 || el[iTop] == el[i0]) 0.0 else (e - el[i0]) / (el[iTop] - el[i0])
        val g00 = g[i0 * n + j0]
        val g01 = g[i0 * n + jj1]
        val g10 = g[iTop * n + j0]
        val g11 = g[iTop * n + jj1]
        val lo = g00 + (g01 - g00) * fa
        val hi = g10 + (g11 - g10) * fa
        return lo + (hi - lo) * fe
    }
}

/**
 * 3D pattern synthesized from the two principal cuts by the summing method used with the 3GPP antenna model (3GPP TR
 * 36.814 Table A.2.1.1-2; see also Gil et al., "A 3D interpolation method for base-station-antenna radiation patterns",
 * IEEE Antennas Propag. Mag. 43(2), 2001): G(φ, θ) = Gpeak + Hn(φ) + Vn(θ), with Hn, Vn the cuts normalized to their
 * own maximum (≤ 0 dB) and optionally floored at −Am. Side and back lobes present in the cuts are preserved; the
 * approximation is exact on both cuts and degrades away from them.
 */
class CutSynthesisPattern(
    horizontal: List<PatternPoint>,
    vertical: List<PatternPoint>,
    private val peakDbi: Double,
    private val maxAttenuationDb: Double?,
) : LocalPattern {
    private val h = Cut(horizontal.map { PatternPoint(wrap180(it.angleDeg), it.gainDb) }, wraps = true)
    private val v = Cut(vertical, wraps = false)

    override fun gainDbi(azimuthDeg: Double, elevationDeg: Double): Double {
        val rel = h.normalized(wrap180(azimuthDeg)) + v.normalized(elevationDeg)
        return peakDbi + (maxAttenuationDb?.let { max(rel, -it) } ?: rel)
    }

    /** One cut, sorted, with linear interpolation (wrapping for azimuth, clamped for elevation). */
    private class Cut(points: List<PatternPoint>, private val wraps: Boolean) {
        private val x: DoubleArray
        private val y: DoubleArray

        init {
            require(points.isNotEmpty()) { "empty pattern cut" }
            val s = points.sortedBy { it.angleDeg }
            val peak = s.maxOf { it.gainDb }
            x = DoubleArray(s.size) { s[it].angleDeg }
            y = DoubleArray(s.size) { s[it].gainDb - peak }
        }

        fun normalized(angle: Double): Double {
            val n = x.size
            var j = 0
            while (j < n && x[j] <= angle) j++
            return when {
                n == 1 -> y[0]
                j in 1 until n -> lerp(x[j - 1], y[j - 1], x[j], y[j], angle)
                !wraps -> if (j == 0) y[0] else y[n - 1]
                j == 0 -> lerp(x[n - 1] - 360.0, y[n - 1], x[0], y[0], angle)
                else -> lerp(x[n - 1], y[n - 1], x[0] + 360.0, y[0], angle)
            }
        }

        private fun lerp(x0: Double, y0: Double, x1: Double, y1: Double, at: Double): Double =
            if (x1 == x0) y0 else y0 + (y1 - y0) * (at - x0) / (x1 - x0)
    }
}

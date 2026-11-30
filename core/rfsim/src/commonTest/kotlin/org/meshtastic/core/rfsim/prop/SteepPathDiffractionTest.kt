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
package org.meshtastic.core.rfsim.prop

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [FresnelParameter.exact] against the P.526 small-angle form and the Fresnel-ellipsoid definition. */
class SteepPathDiffractionTest {
    private val lambda = 299_792_458.0 / 922.875e6

    @Test
    fun exactFormEqualsEquation26OnLowElevationPaths() {
        // The P.526 §4.5.1 hand-calculated geometry of ItuReferenceTest (vb = 2.0007 at 900 MHz) and random gentle
        // paths.
        val l900 = 299_792_458.0 / 900e6
        assertEquals(2.0007, FresnelParameter.exact(4_000.0, 10_000.0, 50.0, 10.0, 10.0, l900), 1e-4)
        var seed = 7L
        fun next(): Double {
            seed = (seed * 6_364_136_223_846_793_005L + 1_442_695_040_888_963_407L)
            return ((seed ushr 11).toDouble() / (1L shl 53))
        }
        repeat(200) {
            val total = 1_000.0 + 20_000.0 * next()
            val d1 = total * (0.2 + 0.6 * next())
            val hts = 10.0 + 40.0 * next()
            val hrs = 2.0 + 20.0 * next()
            val edge = (hts * (total - d1) + hrs * d1) / total + (next() - 0.5) * 20.0
            val e = FresnelParameter.exact(d1, total, edge, hts, hrs, lambda)
            val p = FresnelParameter.paraxial(d1, total, edge, hts, hrs, lambda)
            // Path and edge angles here are < 3°: agreement to O(θ²), well under 1 %.
            assertTrue(abs(e - p) <= 0.01 * abs(p) + 1e-6, "exact $e vs eq. 26 $p")
        }
    }

    @Test
    fun anEdgeOnTheFirstFresnelEllipsoidOfASteepPathHasVOfRootTwo() {
        // P.526-15 §2: the first Fresnel ellipsoid is where r1 + r2 − d = λ/2; there v² = 2 (|v| = √2, J = 0 dB edge
        // of the shadow side), whatever the slope of the path. TX 109 m up, RX 1 m, 100 m apart: −47°.
        val hts = 109.0
        val hrs = 1.0
        val total = 100.0
        // A point on the ellipsoid above the chord at mid path, found by bisection on the excess length.
        var lo = 0.0
        var hi = 30.0
        val mid = (hts + hrs) / 2
        repeat(200) {
            val h = (lo + hi) / 2
            val ex = hypot(50.0, mid + h - hts) + hypot(50.0, mid + h - hrs) - hypot(total, hrs - hts)
            if (ex > lambda / 2) hi = h else lo = h
        }
        assertEquals(sqrt(2.0), FresnelParameter.exact(50.0, total, mid + lo, hts, hrs, lambda), 1e-6)
        // The vertical-height form over-states it on this −47° path.
        assertTrue(FresnelParameter.paraxial(50.0, total, mid + lo, hts, hrs, lambda) > 1.5 * sqrt(2.0))
    }

    @Test
    fun steepPathMatchesEquation26InTheRayFrame() {
        // Eq. 26 is exact to first order when h, d1, d2 are measured in the frame of the ray (h perpendicular, d1/d2
        // slant). Rotate a small perpendicular offset onto a −45° path and compare.
        val hts = 100.0
        val hrs = 0.0
        val total = 100.0
        val slant = hypot(total, hts - hrs)
        val theta = atan2(hrs - hts, total)
        val s1 = 0.4 * slant
        val hPerp = 0.3
        val x = s1 * cos(theta) - hPerp * sin(theta)
        val z = hts + s1 * sin(theta) + hPerp * cos(theta)
        val ref = hPerp * sqrt(2.0 * slant / (lambda * s1 * (slant - s1)))
        val v = FresnelParameter.exact(x, total, z, hts, hrs, lambda)
        assertEquals(ref, v, 0.01 * ref)
        // The vertical-height/horizontal-distance form is ~1/cos^1.5(45°) = 1.68× too large here.
        val p = FresnelParameter.paraxial(x, total, z, hts, hrs, lambda)
        assertEquals(1.0 / cos(PI / 4).let { it * sqrt(it) }, p / v, 0.03)
    }

    @Test
    fun wallInFrontOfAStreetLevelReceiverUnderAHighAntennaIsNotOverstated() {
        // Real-data geometry (docs/prop.md): TX 109.1 m, RX 10.8 m at 186.1 m; a wall top at 22.9 m, 0.7 m before the
        // RX.
        // Hand calculation: r1 = √(185.4² + 86.2²) = 204.459, r2 = √(0.7² + 12.1²) = 12.120, d = √(186.1² + 98.3²) =
        // 210.466 → Δ = 6.113 m → v = √(4Δ/λ) = 8.68; eq. 26 with the vertical h = 11.73 m gives 34.85.
        val v = FresnelParameter.exact(185.4, 186.1, 22.9, 109.1, 10.8, lambda)
        assertEquals(8.68, v, 0.02)
        assertEquals(34.85, FresnelParameter.paraxial(185.4, 186.1, 22.9, 109.1, 10.8, lambda), 0.05)
        val d = doubleArrayOf(0.0, 185.4, 186.1)
        val h = doubleArrayOf(13.1, 22.9, 9.8)
        val b = Bullington.compute(d, h, 3, 109.1, 10.8, lambda, Double.POSITIVE_INFINITY)
        assertEquals(v, b.v, 1e-6)
        assertEquals(P526.knifeEdgeDb(8.68), b.knifeEdgeDb, 0.05)
    }
}

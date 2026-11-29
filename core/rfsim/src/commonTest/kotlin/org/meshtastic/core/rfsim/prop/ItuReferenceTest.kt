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

import org.meshtastic.core.rfsim.model.P2040
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ItuReferenceTest {
    @Test
    fun freeSpaceMatchesP525() {
        // P.525: 32.45 + 20 log10(1000 MHz) + 20 log10(1 km) = 92.45 dB.
        assertEquals(92.45, P525.fsplDb(1_000.0, 1_000.0), 0.01)
        assertEquals(92.45 + 20 * log10(10.0), P525.fsplDb(10_000.0, 1_000.0), 0.01)
    }

    @Test
    fun knifeEdgeMatchesP526ReferencePoints() {
        // P.526-15 Fig. 9 / eq. 31: J(0) = 6.02 dB (exact Fresnel integral; eq. 31 gives 6.03), J(−0.78) ≈ 0,
        // J(1) ≈ 13.9 dB.
        assertEquals(6.02, P526.knifeEdgeDb(0.0), 0.02)
        assertEquals(0.0, P526.knifeEdgeDb(-0.78), 0.01)
        assertEquals(0.0, P526.knifeEdgeDb(-2.0), 0.0)
        assertEquals(13.9, P526.knifeEdgeDb(1.0), 0.05)
    }

    @Test
    fun bullingtonTwoObstaclesMatchesHandCalculation() {
        // Flat earth (k = ∞), 10 km, 900 MHz (λ = 0.333103 m), antennas 10 m; edges 40 m at 3 km and 30 m at 7 km.
        // Hand calculation, P.526-15 §4.5.1 in km/m units:
        //   Stim = max(30/3, 20/7) = 10 m/km; Str = 0 → trans-horizon. Srim = max(30/7, 20/3) = 6.667 m/km.
        //   dbp = (0 + 6.667·10)/(10 + 6.667) = 4.0 km; vb = (10 + 10·4 − 10)·√(0.002·10/(λ·4·6)) = 2.0007.
        //   Luc = J(2.0007) = 19.046 dB; Lb = 19.046 + (1 − e^(−19.046/6))·(10 + 0.2) = 28.819 dB.
        val d = doubleArrayOf(0.0, 3_000.0, 7_000.0, 10_000.0)
        val h = doubleArrayOf(0.0, 40.0, 30.0, 0.0)
        val lambda = 299_792_458.0 / 900e6
        val r = Bullington.compute(d, h, 4, 10.0, 10.0, lambda, Double.POSITIVE_INFINITY)
        assertEquals(false, r.lineOfSight)
        assertEquals(4_000.0, r.breakpointM, 1e-6)
        assertEquals(2.0007, r.v, 1e-4)
        assertEquals(19.046, r.knifeEdgeDb, 0.005)
        assertEquals(28.819, r.lossDb, 0.005)
        // Never a naive sum: two separate knife edges would add to far more.
        val geom = sqrt(2 * 10_000.0 / (lambda * 3_000.0 * 7_000.0))
        val naive = P526.knifeEdgeDb(30.0 * geom) + P526.knifeEdgeDb(20.0 * geom)
        assertTrue(r.knifeEdgeDb < naive)
    }

    @Test
    fun deltaBullingtonAddsOnlyTheSphericalExcess() {
        val n = 101
        val d = DoubleArray(n) { it * 500.0 } // 50 km smooth earth
        val h = DoubleArray(n)
        val cfg = DiffractionConfig()
        val r = DeltaBullington.compute(d, h, n, 10.0, 10.0, 915.0, cfg)
        // Beyond the radio horizon (dlos ≈ 26 km for 10 m antennas, k = 4/3): spherical-earth loss dominates.
        assertTrue(r.sphericalEarthDb > 20.0, "Ldsph=${r.sphericalEarthDb}")
        assertEquals(r.actual.lossDb + maxOf(r.sphericalEarthDb - r.smoothBullingtonDb, 0.0), r.lossDb, 1e-9)
        val flat = DeltaBullington.compute(d, h, n, 10.0, 10.0, 915.0, cfg.copy(kFactor = Double.POSITIVE_INFINITY))
        assertEquals(0.0, flat.sphericalEarthDb, 0.0)
        assertTrue(flat.lossDb < r.lossDb)
    }

    @Test
    fun buildingEntryMatchesP2109Equations() {
        // P.2109-1 eqs. 1–10 + Table 1, hand-computed: traditional, 1 GHz, θ = 0, P = 0.5:
        // 10·log10(10^1.264 + 10^0.91 + 10^−0.3) = 14.313 dB; thermally efficient: 31.011 dB; traditional P = 0.9:
        // 25.356.
        assertEquals(14.313, P2109.lossDb(1.0, 0.0, 0.5, BuildingEntryType.TRADITIONAL), 0.001)
        assertEquals(31.011, P2109.lossDb(1.0, 0.0, 0.5, BuildingEntryType.THERMALLY_EFFICIENT), 0.001)
        assertEquals(25.356, P2109.lossDb(1.0, 0.0, 0.9, BuildingEntryType.TRADITIONAL), 0.001)
        val q = P2109.quantiles(0.915, 10.0, BuildingEntryType.TRADITIONAL)
        assertTrue(q.p10Db < q.medianDb && q.medianDb < q.p90Db)
    }

    @Test
    fun inverseNormalMatchesTables() {
        assertEquals(1.2815516, NormalDist.inverseCdf(0.9), 1e-6)
        assertEquals(-1.959964, NormalDist.inverseCdf(0.025), 1e-6)
        assertEquals(0.0, NormalDist.inverseCdf(0.5), 1e-12)
    }

    @Test
    fun vegetationFollowsP833Saturation() {
        val am = P833.maxAttenuationDb(915.0)
        assertEquals(0.18 * 915.0.pow(0.752), am, 1e-9)
        // Short paths: A ≈ γ·d; long paths saturate at Am.
        assertEquals(0.2 * 5.0, P833.lossDb(5.0, 0.2, am), 0.05)
        assertEquals(am * (1 - exp(-0.2 * 400.0 / am)), P833.lossDb(400.0, 0.2, am), 1e-9)
        assertTrue(P833.lossDb(10_000.0, 0.2, am) <= am)
    }

    @Test
    fun slabTransmissionBehavesPhysically() {
        // A vanishing slab is transparent; metal is opaque; thicker concrete loses more at normal incidence.
        assertEquals(0.0, P2040Slab.transmissionLossDb(P2040.CONCRETE, 0.915, 1e-6, 1.0, true), 1e-3)
        assertTrue(P2040Slab.transmissionLossDb(P2040.METAL, 0.915, 0.001, 1.0, true) > 100.0)
        val thin = P2040Slab.transmissionLossDb(P2040.CONCRETE, 0.915, 0.1, 1.0, true)
        val thick = P2040Slab.transmissionLossDb(P2040.CONCRETE, 0.915, 0.4, 1.0, true)
        assertTrue(thick > thin, "thin=$thin thick=$thick")
        // Oblique incidence costs more than normal incidence (TE).
        assertTrue(
            P2040Slab.transmissionLossDb(P2040.CONCRETE, 0.915, 0.2, 0.3, true) >
                P2040Slab.transmissionLossDb(P2040.CONCRETE, 0.915, 0.2, 1.0, true),
        )
    }

    @Test
    fun lossDistributionKeepsExactMomentsAndQuantiles() {
        val a = LossDistribution.of(listOf(10.0 to 1.0, 20.0 to 1.0))
        val b = LossDistribution.of(listOf(0.0 to 1.0, 10.0 to 1.0))
        val s = a.plus(b).statistics()
        assertEquals(20.0, s.meanDb, 1e-9)
        assertEquals(sqrt(25.0 + 25.0), s.sigmaDb, 1e-9)
        assertTrue(s.p10Db in 9.0..11.0, "p10=${s.p10Db}")
        assertTrue(s.p90Db in 29.0..31.0, "p90=${s.p90Db}")
    }
}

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
package org.meshtastic.core.rfsim.multipath

import org.meshtastic.core.rfsim.model.EnvironmentType
import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.core.rfsim.model.Sourced
import org.meshtastic.core.rfsim.model.ValueSource
import org.meshtastic.core.rfsim.model.Vec3Dto
import org.meshtastic.core.rfsim.multipath.MultipathFixtures.F_HZ
import org.meshtastic.core.rfsim.multipath.MultipathFixtures.path
import kotlin.math.abs
import kotlin.math.log10
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AggregationAndFadingTest {
    private fun refl(dbm: Double, id: String, d: Double = 100.0, az: Double = 0.0) = TracedPath(
        path(PathType.REFLECTED_1, dbm, d, az).copy(interactionPoints = listOf(Vec3Dto(d, 0.0, 0.0))),
        buildingIds = listOf(id),
    )

    @Test
    fun twoEqualIncoherentPathsAdd3Point01Db() {
        val r = MultipathAggregator.incoherent(emptyList(), listOf(refl(-90.0, "a"), refl(-90.0, "b", 120.0)))
        assertEquals(-90.0 + 10 * log10(2.0), r.totalPowerDbm, 1e-9)
        assertEquals(3.0103, r.totalPowerDbm + 90.0, 1e-4)
    }

    @Test
    fun directFamilyTakesTheStrongestNotTheSum() {
        val los = path(PathType.DIFFRACTED, -80.0)
        val pen = path(PathType.PENETRATION, -82.0)
        val r = MultipathAggregator.incoherent(listOf(los, pen), listOf(refl(-90.0, "a")))
        // 10·log10(10^−8 + 10^−9) = −79.586 dBm, not including the −82 dBm alternative.
        assertEquals(10 * log10(1e-8 + 1e-9), r.totalPowerDbm, 1e-9)
        assertEquals(PathType.DIFFRACTED, r.directFamilyChoice?.type)
        assertEquals(PathType.DIFFRACTED, r.dominantMechanism)
        assertFailsWith<IllegalArgumentException> {
            MultipathAggregator.incoherent(emptyList(), listOf(TracedPath(los)))
        }
    }

    @Test
    fun duplicatesAreRemoved() {
        val r = MultipathAggregator.incoherent(emptyList(), listOf(refl(-90.0, "a"), refl(-90.0, "a")))
        assertEquals(-90.0, r.totalPowerDbm, 1e-9)
        assertEquals(1, r.contributing.size)
    }

    @Test
    fun diffuseIsAddedAndKeptSeparate() {
        val diffuse = TracedPath(path(PathType.DIFFUSE_SCATTER, -90.0))
        val r = MultipathAggregator.incoherent(listOf(path(PathType.DIRECT_LOS, -90.0)), listOf(diffuse))
        assertEquals(-90.0 + 10 * log10(2.0), r.totalPowerDbm, 1e-9)
        assertEquals(r.diffuseMw, r.specularMw, 1e-18)
    }

    @Test
    fun coherentAverageOverBandAndJitterApproachesIncoherentMean() {
        // Two equal paths arriving from opposite directions: averaged over position jitter |1 + e^{jφ}|² → 2.
        val a = refl(-90.0, "a", 100.0, 0.0)
        val b = refl(-90.0, "b", 137.3, 180.0)
        val c =
            CoherentSum.average(
                emptyList(),
                listOf(a, b),
                F_HZ,
                CoherentConfig(bandwidthHz = 250e3, jitterSamples = 64),
            )
        assertTrue(abs(c.meanPowerDbm - (-90.0 + 3.0103)) < 1.5, "coherent mean ${c.meanPowerDbm}")
        assertTrue(c.minSampleDbm < c.meanPowerDbm && c.maxSampleDbm > c.meanPowerDbm)
        // Reproducible with the same seed.
        val again =
            CoherentSum.average(
                emptyList(),
                listOf(a, b),
                F_HZ,
                CoherentConfig(bandwidthHz = 250e3, jitterSamples = 64),
            )
        assertEquals(c, again)
    }

    @Test
    fun fadingPercentilesAreOrderedAndReproducible() {
        val agg = MultipathAggregator.incoherent(listOf(path(PathType.DIRECT_LOS, -100.0)), listOf(refl(-106.0, "a")))
        val sigma = FadingModel.defaultShadowingSigma(EnvironmentType.URBAN)
        assertEquals(ValueSource.DEFAULT_ASSUMPTION, sigma.source)
        val s = FadingModel(samples = 20_000, seed = 7).evaluate(agg, sigma)
        assertTrue(s.p10Dbm < s.medianDbm && s.medianDbm < s.p90Dbm, "$s")
        assertEquals(s.medianDbm - s.p10Dbm, s.fadeMargin90Db, 1e-12)
        // K = P_dominant / rest = 10^(6/10) → 6 dB.
        assertEquals(6.0, s.riceanKDb, 1e-9)
        assertEquals(PathType.DIRECT_LOS, s.dominantMechanism)
        assertEquals(s, FadingModel(samples = 20_000, seed = 7).evaluate(agg, sigma))
    }

    @Test
    fun pureShadowingReproducesLogNormalPercentiles() {
        // A lone steady path (K capped at 30 dB) with σ = 8 dB: P10/P90 = median ∓ 1.2816·σ = ∓10.25 dB.
        val agg = MultipathAggregator.incoherent(listOf(path(PathType.DIRECT_LOS, -100.0)), emptyList())
        val s = FadingModel(samples = 40_000, seed = 3).evaluate(agg, Sourced.user(8.0))
        assertEquals(-100.0, s.medianDbm, 0.3)
        assertEquals(-100.0 - 10.25, s.p10Dbm, 0.4)
        assertEquals(-100.0 + 10.25, s.p90Dbm, 0.4)
        assertTrue(s.predictionSigmaDb in 7.5..8.5)
    }
}

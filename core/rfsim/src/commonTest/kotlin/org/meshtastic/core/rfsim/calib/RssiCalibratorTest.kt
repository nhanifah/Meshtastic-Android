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

import org.meshtastic.core.rfsim.calib.Synthetic.gaussian
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RssiCalibratorTest {
    private val wideOffset = CalibrationTerms.HARDWARE_OFFSET_DB.copy(priorSd = 100.0, lower = -100.0, upper = 100.0)

    /** Truth: offset 3 dB, N(0, 2²) noise, 10 % gross outliers at +30 dB. */
    private fun outlierData(): List<CalibrationSample> {
        val rnd = Random(7)
        val pos = Synthetic.positions(400, 3000.0, rnd)
        return pos.mapIndexed { i, p ->
            val outlier = i % 10 == 0
            val meas = -100.0 + 3.0 + 2.0 * gaussian(rnd) + if (outlier) 30.0 else 0.0
            Synthetic.sample(i, p, meas)
        }
    }

    @Test
    fun huberResistsOutliersWhereOlsDoesNot() {
        val data = outlierData()
        val huber = RssiCalibrator.fit(data, listOf(wideOffset), RssiCalibrationConfig(loss = RobustLoss.HUBER))
        val tukey = RssiCalibrator.fit(data, listOf(wideOffset), RssiCalibrationConfig(loss = RobustLoss.TUKEY))
        val ols = RssiCalibrator.fit(data, listOf(wideOffset), RssiCalibrationConfig(loss = RobustLoss.SQUARED))
        // OLS mean is pulled to ≈ 3 + 0.1·30 = 6 dB.
        assertTrue(abs(ols.parameters[0].value - 6.0) < 0.6, "ols ${ols.parameters[0].value}")
        assertTrue(abs(huber.parameters[0].value - 3.0) < 0.8, "huber ${huber.parameters[0].value}")
        assertTrue(abs(tukey.parameters[0].value - 3.0) < 0.4, "tukey ${tukey.parameters[0].value}")
        // MAD σ ignores the outliers: ≈ 2 dB.
        assertTrue(abs(tukey.shadowSigmaDb - 2.0) < 0.4, "sigma ${tukey.shadowSigmaDb}")
    }

    /** Truth: offset 2 dB, building scale 1.5, diffraction scale 0.8, σ = 3 dB. */
    private fun truthData(n: Int, seed: Int, vegetation: Double? = null, buildingScale: Double = 1.5) =
        Random(seed).let { rnd ->
            Synthetic.positions(n, 4000.0, rnd).mapIndexed { i, p ->
                val b = rnd.nextDouble() * 20
                val d = rnd.nextDouble() * 15
                val f = buildMap {
                    put(FeatureKeys.BUILDING_LOSS_DB, b)
                    put(FeatureKeys.DIFFRACTION_LOSS_DB, d)
                    vegetation?.let { put(FeatureKeys.VEGETATION_LOSS_DB, it) }
                }
                // Physics applied the losses at scale 1; truth applies them at the true scales.
                val meas = -100.0 + 2.0 - (buildingScale - 1) * b - (0.8 - 1) * d + 3.0 * gaussian(rnd)
                Synthetic.sample(i, p, meas, features = f)
            }
        }

    @Test
    fun syntheticTruthRecoveredWithinPosteriorInterval() {
        val fit = RssiCalibrator.fit(truthData(800, 11))
        val truth = mapOf("hardwareOffsetDb" to 2.0, "buildingPenetrationScale" to 1.5, "diffractionScale" to 0.8)
        for ((name, value) in truth) {
            val p = fit.parameters.first { it.name == name }
            assertEquals(Identifiability.IDENTIFIED, p.status, name)
            assertTrue(abs(p.value - value) < 3 * p.posteriorSd, "$name ${p.value} ± ${p.posteriorSd} vs $value")
            assertTrue(p.posteriorSd < 0.5 * p.term.priorSd, name)
        }
        assertEquals(Identifiability.NO_DATA, fit.parameters.first { it.name == "clutterDbPerKm" }.status)
        assertTrue(abs(fit.shadowSigmaDb - 3.0) < 0.5, "sigma ${fit.shadowSigmaDb}")
    }

    @Test
    fun nonIdentifiableParameterStaysAtPrior() {
        // Vegetation loss present but only 0.01 dB: the data cannot move a scale on it.
        val fit = RssiCalibrator.fit(truthData(800, 12, vegetation = 0.01))
        val veg = fit.parameters.first { it.name == "vegetationScale" }
        assertEquals(Identifiability.NOT_IDENTIFIABLE, veg.status)
        assertEquals(veg.term.priorMean, veg.value)
        assertEquals(veg.term.priorSd, veg.posteriorSd)
    }

    @Test
    fun boundsAreRespected() {
        // Truth scale −1 (buildings adding gain) is non-physical; the fit must stop at the lower bound 0.
        val fit = RssiCalibrator.fit(truthData(800, 13, buildingScale = -1.0))
        val b = fit.parameters.first { it.name == "buildingPenetrationScale" }
        assertEquals(0.0, b.value, 1e-9)
        assertTrue(b.atBound)
        fit.parameters.forEach { assertTrue(it.value in it.term.lower..it.term.upper, it.name) }
    }

    @Test
    fun freeParametersCappedByEffectiveSampleSize() {
        val fit = RssiCalibrator.fit(truthData(30, 14))
        assertEquals(1, fit.maxFreeParameters)
        assertEquals(Identifiability.IDENTIFIED, fit.parameters.first { it.name == "hardwareOffsetDb" }.status)
        assertEquals(
            Identifiability.CAPPED_BY_SAMPLE_SIZE,
            fit.parameters.first { it.name == "buildingPenetrationScale" }.status,
        )
    }

    @Test
    fun networkAndMissedSamplesNeverEnterRssiFit() {
        val rnd = Random(3)
        val pos = Synthetic.positions(3, 100.0, rnd)
        val data =
            listOf(
                Synthetic.sample(0, pos[0], -90.0),
                Synthetic.sample(1, pos[1], -50.0, scope = SampleScope.NETWORK),
                Synthetic.sample(2, pos[2], null, received = false),
            )
        assertEquals(listOf("x0"), RssiCalibrator.rssiSamples(data).map { it.id })
    }

    @Test
    fun positionIsRejectedAsFeature() {
        assertFailsWith<IllegalArgumentException> { CalibrationTerms.HARDWARE_OFFSET_DB.copy(featureKey = "latitude") }
        assertFailsWith<IllegalArgumentException> { FeatureKeys.requireAllowed(listOf("lon")) }
    }

    @Test
    fun effectiveSampleSizeIsKish() {
        // (1+1+2)² / (1+1+4) = 16/6.
        assertEquals(16.0 / 6.0, RssiCalibrator.effectiveSampleSize(doubleArrayOf(1.0, 1.0, 2.0)), 1e-12)
    }
}

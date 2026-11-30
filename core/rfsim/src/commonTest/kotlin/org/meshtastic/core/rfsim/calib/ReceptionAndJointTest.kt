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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReceptionAndJointTest {
    /** Truth: P = sigmoid((SINR + shift − (−10)) / 2). TRACK rows (received = null) are mixed in. */
    private fun labels(n: Int, seed: Int, shiftDb: Double = 0.0, scope: SampleScope = SampleScope.DIRECT_LINK) =
        Random(seed).let { rnd ->
            Synthetic.positions(n, 3000.0, rnd).mapIndexed { i, p ->
                val sinr = -25 + 30 * rnd.nextDouble()
                val pr = RobustStats.sigmoid((sinr + shiftDb + 10) / 2)
                val rec = if (i % 7 == 0) null else rnd.nextDouble() < pr
                Synthetic.sample(i, p, null, received = rec, sinr = sinr, scope = scope)
            }
        }

    @Test
    fun sigmoidRecoversThresholdAndWidth() {
        val data = labels(6000, 21)
        val fit = assertNotNull(ReceptionModel.fitSigmoid(data, SampleScope.DIRECT_LINK))
        val thr = fit.thresholdDb
        assertTrue(abs(thr + 10) < 3 * fit.thresholdSdDb + 0.05, "thr $thr ± ${fit.thresholdSdDb}")
        assertTrue(abs(fit.widthDb - 2) < 0.25, "width ${fit.widthDb}")
        assertEquals(data.count { it.received != null }, fit.n, "TRACK rows must not be labels")
    }

    @Test
    fun directAndNetworkModelsAreSeparate() {
        val direct = labels(2000, 22)
        val network = labels(2000, 23, shiftDb = -8.0, scope = SampleScope.NETWORK).map { it.copy(id = "n" + it.id) }
        val d = assertNotNull(ReceptionModel.fitSigmoid(direct + network, SampleScope.DIRECT_LINK))
        val n = assertNotNull(ReceptionModel.fitSigmoid(direct + network, SampleScope.NETWORK))
        assertTrue(abs(d.thresholdDb + 10) < 1.0, "direct ${d.thresholdDb}")
        assertTrue(abs(n.thresholdDb + 2) < 1.0, "network ${n.thresholdDb}")
    }

    @Test
    fun oneClassGivesNoModel() {
        val data = labels(200, 24).map { it.copy(received = true) }
        assertNull(ReceptionModel.fitSigmoid(data, SampleScope.DIRECT_LINK))
        assertNull(ReceptionModel.fitLogistic(data, SampleScope.DIRECT_LINK))
    }

    @Test
    fun logisticUsesSinrAndPresetFeatures() {
        val rnd = Random(25)
        val data =
            labels(3000, 25).map {
                val preset = if (rnd.nextBoolean()) "preset:LONG_FAST" else "preset:MEDIUM_FAST"
                it.copy(features = mapOf(preset to 1.0, FeatureKeys.SPEED_MPS to rnd.nextDouble() * 10))
            }
        val m = assertNotNull(ReceptionModel.fitLogistic(data, SampleScope.DIRECT_LINK))
        val kSinr = m.featureNames.indexOf(FeatureKeys.PHYSICS_SINR_DB)
        assertTrue(kSinr >= 0 && m.coefficients[kSinr] > 1.0, "SINR coefficient ${m.coefficients}")
        assertTrue("preset:LONG_FAST" in m.featureNames)
        // Speed is irrelevant in the truth: its standardized coefficient stays small.
        assertTrue(abs(m.coefficients[m.featureNames.indexOf(FeatureKeys.SPEED_MPS)]) < 0.2)
        val probe = data.first().copy(physicsSinrDb = 5.0)
        assertTrue(m.predict(probe) > 0.9)
    }

    /** Truth: hardware offset +3 dB shifts both RSSI and SINR; reception threshold −10 dB, width 2 dB. */
    private fun jointData(): List<CalibrationSample> {
        val rnd = Random(31)
        val pos = Synthetic.positions(1500, 4000.0, rnd)
        return pos.mapIndexed { i, p ->
            val phys = -110 + 20 * rnd.nextDouble()
            val sinr = phys + 95
            val pr = RobustStats.sigmoid((sinr + 3 + 10) / 2)
            val rec = rnd.nextDouble() < pr
            val meas = if (rec) phys + 3 + 2 * gaussian(rnd) else null
            Synthetic.sample(i, p, meas, received = rec, physics = phys, sinr = sinr)
        }
    }

    @Test
    fun jointCalibrationRecoversSharedOffsetAndCurve() {
        val fit = JointCalibrator.fit(jointData(), listOf(CalibrationTerms.HARDWARE_OFFSET_DB))
        val off = fit.parameters.single()
        assertEquals(Identifiability.IDENTIFIED, off.status)
        assertTrue(abs(off.value - 3) < 0.5, "offset ${off.value}")
        val r = assertNotNull(fit.reception)
        assertTrue(abs(r.thresholdDb + 10) < 1.0, "thr ${r.thresholdDb}")
        assertTrue(abs(r.widthDb - 2) < 0.5, "width ${r.widthDb}")
        assertEquals(0, fit.censoredCount, "censoring is off by default")
    }

    @Test
    fun censoredTermOnlyWhenDefensibleAndSensitivityKnown() {
        val data = jointData().map { it.copy(features = it.features + (FeatureKeys.SENSITIVITY_DBM to -125.0)) }
        val fit =
            JointCalibrator.fit(
                data,
                listOf(CalibrationTerms.HARDWARE_OFFSET_DB),
                JointConfig(censoringDefensible = true),
            )
        assertEquals(data.count { it.received == false }, fit.censoredCount)
        assertTrue(fit.parameters.single().value.isFinite())
    }
}

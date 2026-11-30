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
package org.meshtastic.core.rfsim.engine

import org.meshtastic.core.rfsim.calib.SampleScope
import org.meshtastic.core.rfsim.geo.Wgs84
import kotlin.math.PI
import kotlin.math.log10
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhysicalBoundCheckTest {
    private val fx = EngineFixtures
    private val yagi = YagiPrior.sevenElement(EngineFixtures.F_MHZ, 0.0)
    private val config = fx.config(radiusM = 2_000.0).let { it.copy(transmitter = it.transmitter.copy(antenna = yagi)) }

    private fun fsplDb(dM: Double) = 20 * log10(4 * PI * dM * EngineFixtures.F_MHZ * 1e6 / 299_792_458.0)

    @Test
    fun boundMatchesHandCalculation() {
        // 22 dBm + 13 dBi (Yagi upper prior) + 3 dBi (whip upper prior) + 6 dB tolerance − FSPL(d − 2·20 m).
        // At d = 540 m: FSPL(500 m, 922.875 MHz) = 85.730 dB → bound −41.730 dBm.
        val check = PhysicalBoundCheck(config)
        val r = assertNotNull(check.check(-40.0, 540.0))
        assertEquals(500.0, r.minDistanceM, 1e-9)
        assertEquals(85.730, fsplDb(500.0), 0.001)
        assertEquals(22.0 + 13.0 + 3.0 + 6.0 - fsplDb(500.0), r.upperBoundDbm, 1e-9)
        assertEquals(PhysicalBoundFlag.IMPLAUSIBLE_ABOVE_FREE_SPACE, r.flag)
        assertEquals(PhysicalBoundFlag.PLAUSIBLE, check.check(-45.0, 540.0)!!.flag)
        // A reported accuracy replaces the 20 m default; near the TX the distance floor is 1 m (no cut-off).
        assertEquals(530.0, check.check(-40.0, 540.0, gpsAccuracyM = 5.0)!!.minDistanceM, 1e-9)
        assertEquals(1.0, check.check(-40.0, 30.0)!!.minDistanceM, 1e-9)
        assertNull(check.check(null, 540.0))
    }

    @Test
    fun upperPriorsNeverUndercutTheStatedGain() {
        val c = PhysicalBoundConfig()
        assertEquals(13.0, c.maxGainDbi(yagi))
        assertEquals(3.0, c.maxGainDbi(fx.omni(2.15)))
        assertEquals(5.0, c.maxGainDbi(fx.omni(5.0)))
    }

    @Test
    fun bridgeFlagsAndZeroWeightsImplausibleSamplesButKeepsThem() {
        val scene = fx.scene(emptyList())
        val bridge = CalibrationBridge(scene, config)
        val near = fx.at(0.0, 600.0)
        val d = Wgs84.inverse(config.transmitter.position, near).distanceM
        val bound = 44.0 - fsplDb(d - 40.0)
        fun obs(id: String, rssi: Double) =
            Observation(id, near, rssi, true, SampleScope.DIRECT_LINK, "s", weight = 0.8)
        val s = bridge.samples(listOf(obs("ok", bound - 1.0), obs("bad", bound + 10.0))).associateBy { it.id }
        assertEquals(2, s.size)
        assertEquals(0.8, s.getValue("ok").weight)
        assertEquals(0.0, s.getValue("ok").features[CalibrationBridge.IMPLAUSIBLE_ABOVE_FREE_SPACE])
        assertEquals(0.0, s.getValue("bad").weight)
        assertEquals(1.0, s.getValue("bad").features[CalibrationBridge.IMPLAUSIBLE_ABOVE_FREE_SPACE])
        assertEquals(10.0, s.getValue("bad").features.getValue(CalibrationBridge.BOUND_EXCESS_DB), 0.01)
        // Reported but not excluded when the caller opts out.
        val keep =
            CalibrationBridge(scene, config, excludeImplausible = false).samples(listOf(obs("bad", bound + 10.0)))
        assertEquals(0.8, keep.single().weight)
        assertTrue(keep.single().features.getValue(CalibrationBridge.IMPLAUSIBLE_ABOVE_FREE_SPACE) > 0.0)
    }
}

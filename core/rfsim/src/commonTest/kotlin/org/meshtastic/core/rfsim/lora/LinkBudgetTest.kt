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
package org.meshtastic.core.rfsim.lora

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LinkBudgetTest {
    private val budget = LinkBudget(LoraPresets.modulation(LoraPreset.LONG_FAST))

    @Test
    fun symmetricLinkIsReciprocal() {
        val a = LinkNode("A", txPowerDbm = 22.0, antennaGainDbi = 2.0, cableLossDb = 1.0)
        val b = LinkNode("B", txPowerDbm = 22.0, antennaGainDbi = 2.0, cableLossDb = 1.0)
        val l = budget.evaluate(a, b, propagationLossDb = 140.0)
        // Pr = 22 + 2 + 2 − 1 − 1 − 140 = −116 dBm both ways.
        assertEquals(-116.0, l.forward.rssiDbm, 1e-12)
        assertEquals(l.forward.rssiDbm, l.reverse.rssiDbm, 1e-12)
        assertEquals(l.forward.marginDb, l.reverse.marginDb, 1e-12)
        assertEquals(l.forward.deliveryProbability * l.reverse.deliveryProbability, l.bidirectionalProbability, 1e-12)
        assertFalse(l.asymmetric)
        assertTrue(l.warnings.isEmpty())
    }

    @Test
    fun differentPowerAndNoiseMakeAnAsymmetricLink() {
        val a = LinkNode("A", txPowerDbm = 30.0, antennaGainDbi = 0.0)
        val b = LinkNode("B", txPowerDbm = 17.0, antennaGainDbi = 0.0, localInterferenceDbm = listOf(-115.0))
        val l = budget.evaluate(a, b, propagationLossDb = 145.0)
        // Propagation is reciprocal: the RSSI difference is exactly the TX power difference.
        assertEquals(13.0, l.forward.rssiDbm - l.reverse.rssiDbm, 1e-12)
        assertTrue(l.asymmetric)
        assertTrue(l.warnings.any { it.startsWith("Asymmetric") })
        // B's local interference raises its noise-plus-interference above the thermal floor (linear sum).
        assertTrue(l.forward.noisePlusInterferenceDbm > l.forward.noiseFloorDbm)
        assertEquals(l.reverse.noiseFloorDbm, l.reverse.noisePlusInterferenceDbm, 1e-12)
    }

    @Test
    fun ackReliabilityImprovesWithAttempts() {
        val n = LinkNode("N", txPowerDbm = 20.0, antennaGainDbi = 0.0)
        val one = budget.evaluate(n, n.copy(name = "M"), 150.5, attempts = 1)
        val three = budget.evaluate(n, n.copy(name = "M"), 150.5, attempts = 3)
        assertEquals(one.bidirectionalProbability, one.ackReliability, 1e-12)
        assertTrue(three.ackReliability > one.ackReliability)
    }

    @Test
    fun eirpErpAndComplianceWarnings() {
        val c = RegionalCompliance()
        assertEquals(27.0 + 3.0 - 1.0, RegionalCompliance.eirpDbm(27.0, 3.0, 1.0), 1e-12)
        assertEquals(29.0 - 2.15, RegionalCompliance.erpFromEirpDbm(29.0), 1e-12)
        val eu = assertNotNull(c.limit("EU_868_H1_4"))
        // 27 dBm + 3 dBi − 0 dB = 30 dBm EIRP = 27.85 dBm ERP > 27 dBm ERP.
        val over = c.check(eu, TransmitterSetup(27.0, 3.0, 0.0, 869.525, 250.0, dutyCyclePercent = 12.0))
        assertTrue(over.warnings.any { it.code == "POWER" })
        assertTrue(over.warnings.any { it.code == "DUTY_CYCLE" })
        val ok = c.check(eu, TransmitterSetup(20.0, 2.15, 0.0, 869.525, 125.0, dutyCyclePercent = 1.0))
        assertTrue(ok.warnings.isEmpty(), "${ok.warnings}")
        // Indonesia has no verified number: the check says so instead of inventing one.
        val id = assertNotNull(c.limit("ID_920_923"))
        val idReport = c.check(id, TransmitterSetup(20.0, 2.0, 0.0, 921.0, 125.0))
        assertTrue(idReport.warnings.any { it.code == "LIMIT_UNVERIFIED" })
        assertTrue(idReport.warnings.any { it.code == "POWER_LIMIT_UNKNOWN" })
        // The user can configure it.
        val configured = c.withLimit(id.copy(maxPowerDbm = 16.0, status = LimitStatus.USER_PROVIDED, source = "user"))
        val r =
            configured.check(
                assertNotNull(configured.limit("ID_920_923")),
                TransmitterSetup(20.0, 2.0, 0.0, 921.0, 125.0),
            )
        assertTrue(r.warnings.any { it.code == "POWER" })
        // LONG_FAST 250 kHz centred 869.525 MHz spills outside 869.40–869.65? 869.400–869.650: exactly inside.
        assertTrue(over.warnings.none { it.code == "OUT_OF_BAND" })
        // 10 % duty cycle = 360 s of airtime per hour.
        assertEquals(10.0, RegionalCompliance.dutyCyclePercent(1_000.0, 360.0), 1e-12)
    }
}

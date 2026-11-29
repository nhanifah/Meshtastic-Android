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

import kotlin.math.abs
import kotlin.math.log10
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LoraPhyTest {
    private val briefPresets =
        listOf(
            LoraPreset.LONG_FAST,
            LoraPreset.LONG_SLOW,
            LoraPreset.VERY_LONG_SLOW,
            LoraPreset.LONG_MODERATE,
            LoraPreset.LONG_TURBO,
            LoraPreset.MEDIUM_SLOW,
            LoraPreset.MEDIUM_FAST,
            LoraPreset.SHORT_SLOW,
            LoraPreset.SHORT_FAST,
            LoraPreset.SHORT_TURBO,
        )

    @Test
    fun presetTableMatchesFirmware() {
        // Firmware modemPresetToParams: LONG_FAST SF11 / 250 kHz / 4/5; LONG_SLOW SF12 / 125 / 4/8; SHORT_TURBO SF7 /
        // 500.
        val lf = LoraPresets.modulation(LoraPreset.LONG_FAST)
        assertEquals(11, lf.spreadingFactor)
        assertEquals(250_000.0, lf.bandwidthHz)
        assertEquals(5, lf.codingRateDenominator)
        assertEquals(16, lf.preambleSymbols)
        assertEquals(406_250.0, LoraPresets.modulation(LoraPreset.LONG_SLOW, wideLora = true).bandwidthHz)
        assertEquals(62_500.0, LoraPresets.modulation(LoraPreset.NARROW_FAST, wideLora = true).bandwidthHz)
        // A coding-rate override applies only when it raises the preset's rate.
        assertEquals(7, LoraPresets.modulation(LoraPreset.LONG_FAST, codingRateOverride = 7).codingRateDenominator)
        assertEquals(8, LoraPresets.modulation(LoraPreset.LONG_SLOW, codingRateOverride = 6).codingRateDenominator)
    }

    @Test
    fun presetAvailabilityFollowsFirmwareVersion() {
        assertFalse(LoraPreset.VERY_LONG_SLOW.availableIn(FirmwareVersion(2, 6, 5)))
        assertTrue(LoraPreset.VERY_LONG_SLOW.availableIn(FirmwareVersion(2, 6, 4)))
        assertFalse(LoraPreset.LONG_TURBO.availableIn(FirmwareVersion.parse("2.7.16.abcdef")))
        assertTrue(LoraPreset.LONG_TURBO.availableIn(FirmwareVersion.parse("2.7.17")))
        assertTrue(LoraPresets.available(null).size == LoraPreset.entries.size)
        assertNull(FirmwareVersion.parse("garbage"))
    }

    @Test
    fun sensitivityDiffersByPreset() {
        val s = briefPresets.map { LoraPhy.sensitivity(LoraPresets.modulation(it)).dbm }
        assertEquals(s.size, s.map { (it * 100).toLong() }.toSet().size, "every preset has its own sensitivity: $s")
        // Slower presets are more sensitive.
        assertTrue(sens(LoraPreset.LONG_SLOW) < sens(LoraPreset.LONG_FAST))
        assertTrue(sens(LoraPreset.LONG_FAST) < sens(LoraPreset.MEDIUM_FAST))
        assertTrue(sens(LoraPreset.MEDIUM_FAST) < sens(LoraPreset.SHORT_FAST))
        assertTrue(sens(LoraPreset.SHORT_FAST) < sens(LoraPreset.SHORT_TURBO))
    }

    @Test
    fun longFastSensitivityIsPlausible() {
        // −174 + 10·log10(250 000) + 6 − 17.5 + 1 = −130.52 dBm, inside the expected −127…−131 dBm band.
        val s = LoraPhy.sensitivity(LoraPresets.modulation(LoraPreset.LONG_FAST), noiseFigureDb = 6.0)
        assertEquals(-174 + 10 * log10(250_000.0) + 6 - 17.5 + 1, s.dbm, 1e-9)
        assertTrue(s.dbm in -131.0..-127.0, "${s.dbm}")
        assertEquals(SensitivityBasis.MODEL, s.basis)
    }

    @Test
    fun modelReproducesSx1276DatasheetWithin1Point5Db() {
        for (bw in listOf(125_000.0, 250_000.0)) {
            for (sf in 7..12) {
                val m = LoraModulation(sf, bw, 5)
                val ds = LoraPhy.sensitivity(m, chipset = Chipset.SX1276)
                assertEquals(SensitivityBasis.DATASHEET, ds.basis)
                val model = LoraPhy.sensitivity(m, noiseFigureDb = 6.0, implementationLossDb = 1.0)
                assertTrue(abs(model.dbm - ds.dbm) <= 1.5, "SF$sf/$bw model ${model.dbm} vs datasheet ${ds.dbm}")
            }
        }
        // No verified SX1262 table: the model is used, not a made-up datasheet value.
        assertEquals(
            SensitivityBasis.MODEL,
            LoraPhy.sensitivity(LoraModulation(11, 250e3, 5), chipset = Chipset.SX1262).basis,
        )
        assertEquals(-140.0, LoraPhy.sensitivity(LoraModulation(11, 250e3, 5), measuredDbm = -140.0).dbm)
    }

    @Test
    fun airtimeMatchesSemtechReferenceValues() {
        // AN1200.13 / SX1276 §4.1.1.7 hand calc, SF7 / 125 kHz / 4/5, 8-symbol preamble, explicit header, CRC, 20 B:
        // payload symbols 8 + ceil(176/28)·5 = 43, Tsym 1.024 ms → (8 + 4.25 + 43)·1.024 = 56.576 ms (Semtech
        // calculator).
        assertEquals(56.576, LoraPhy.airtimeMs(LoraModulation(7, 125e3, 5, preambleSymbols = 8), 20), 1e-9)
        // LoRaWAN SF12 / 125 kHz, 64 B PHY payload (51 B application + 13 B MAC), LDRO on: 2793.472 ms, the widely
        // quoted
        // 2.79 s maximum time on air of a DR0 uplink.
        assertEquals(2793.472, LoraPhy.airtimeMs(LoraModulation(12, 125e3, 5, preambleSymbols = 8), 64), 1e-6)
    }

    @Test
    fun ldroFollowsTheSixteenMillisecondRule() {
        assertTrue(LoraPhy.ldroRequired(LoraPresets.modulation(LoraPreset.LONG_SLOW)))
        assertTrue(LoraPhy.ldroRequired(LoraPresets.modulation(LoraPreset.LONG_MODERATE)))
        assertFalse(LoraPhy.ldroRequired(LoraPresets.modulation(LoraPreset.LONG_FAST)))
    }

    @Test
    fun noiseAndInterferenceAddInLinearDomain() {
        val n = LoraPhy.noiseFloorDbm(125e3, 6.0)
        assertEquals(n + 10 * log10(2.0), LoraPhy.noisePlusInterferenceDbm(n, listOf(n)), 1e-9)
        assertEquals(3.0103, LoraPhy.noisePlusInterferenceDbm(n, listOf(n)) - n, 1e-4)
        assertEquals(-3.0103, LoraPhy.sinrDb(n, n, listOf(n)) - LoraPhy.sinrDb(n, n), 1e-4)
        // Two interferers at −100 dBm each on a −120 dBm floor: 10·log10(2·10⁻¹⁰ + 10⁻¹²) = −96.968 dBm.
        assertEquals(10 * log10(2e-10 + 1e-12), LoraPhy.noisePlusInterferenceDbm(-120.0, listOf(-100.0, -100.0)), 1e-9)
    }

    @Test
    fun receptionProbability() {
        val m = LoraPresets.modulation(LoraPreset.LONG_FAST)
        val r = ReceptionModel()
        // Default threshold = required SNR (−17.5) + implementation loss (1) = −16.5 dB → 50 % there.
        assertEquals(0.5, r.probability(-16.5, m), 1e-12)
        assertTrue(r.probability(-10.0, m) > 0.99)
        val curve = PerCurve(listOf(-20.0, -15.0, -10.0), listOf(1.0, 0.2, 0.0))
        val measured = ReceptionModel(perCurve = curve)
        assertEquals(1 - 0.6, measured.probability(-17.5, m), 1e-12)
        assertEquals(0.0, measured.probability(-30.0, m), 1e-12)
        assertEquals(1.0, measured.probability(0.0, m), 1e-12)
    }

    private fun sens(p: LoraPreset) = LoraPhy.sensitivity(LoraPresets.modulation(p)).dbm
}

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
package org.meshtastic.core.rfsim.antenna

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PatternImportTest {
    @Test
    fun csvCutsSynthesizeA3dPatternKeepingTheBackLobe() {
        val h =
            PatternImport.parseCsvCut(
                """
                angle,gain
                # yagi horizontal cut, dBi
                0,11
                30,8
                90,-5
                150,-9
                180,-6
                210,-9
                270,-5
                330,8
                """
                    .trimIndent(),
            )
        val v = PatternImport.parseCsvCut("-90;-20\n-15;8\n0;11\n15;8\n90;-20")
        assertEquals(8, h.size)
        val p =
            AntennaPattern.of(
                AntennaProfile(
                    "y",
                    "yagi",
                    AntennaType.YAGI_UDA,
                    915.0,
                    11.0,
                    measuredPattern = MeasuredPattern(horizontalCut = h, verticalCut = v),
                    patternSource = PatternSource.DATASHEET,
                ),
            )
        val d = { az: Double, el: Double -> AntennaOrientation.direction(az, el) }
        assertEquals(11.0, p.gainDbi(d(0.0, 0.0)), 1e-9)
        // The measured back lobe (−6 at 180°, deeper −9 at ±150°) survives the synthesis.
        assertEquals(-6.0, p.gainDbi(d(180.0, 0.0)), 1e-9)
        assertEquals(-9.0, p.gainDbi(d(150.0, 0.0)), 1e-9)
        // Summing: off both cuts the two normalized attenuations add (−3 dB az 30°, −3 dB el 15°).
        assertEquals(11.0 - 3.0 - 3.0, p.gainDbi(d(30.0, 15.0)), 1e-9)
        assertTrue(p.notes.any { it.contains("summing") })
    }

    @Test
    fun csvRejectsGarbageAfterData() {
        assertFailsWith<PatternImportException> { PatternImport.parseCsvCut("0,1\nfoo,bar") }
    }

    @Test
    fun jsonUsesSpecFieldNamesAndRoundTrips() {
        val profile =
            AntennaProfile(
                "a",
                "omni",
                AntennaType.OMNI,
                868.0,
                5.8,
                verticalHpbwDeg = 22.0,
                polarization = Polarization.VERTICAL,
                patternSource = PatternSource.DATASHEET,
            )
        val text = PatternImport.encodeProfile(profile)
        for (key in listOf("frequency_mhz", "gain_dbi", "vertical_hpbw_deg", "mechanical_tilt_deg", "pattern_source")) {
            assertTrue(text.contains("\"$key\""), key)
        }
        assertEquals(profile, PatternImport.decodeProfile(text))
    }

    @Test
    fun missingBeamwidthIsInferredAndNoted() {
        val p =
            AntennaPattern.of(
                AntennaProfile("o", "omni", AntennaType.OMNI, 915.0, 5.0, patternSource = PatternSource.USER_PROVIDED),
            )
        assertTrue(p.notes.any { it.contains("inferred") })
        assertTrue(p.notes.any { it.contains("default Am") })
        assertEquals(5.0, p.gainDbi(AntennaOrientation.direction(123.0, 0.0)), 1e-9)
    }
}

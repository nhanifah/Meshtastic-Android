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

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AntennaPatternTest {
    private fun sector(az: Double = 0.0, tilt: Double = 0.0, eTilt: Double = 0.0) = AntennaProfile(
        id = "s",
        name = "sector",
        type = AntennaType.SECTOR,
        frequencyMHz = 915.0,
        gainDbi = 15.0,
        horizontalHpbwDeg = 65.0,
        verticalHpbwDeg = 10.0,
        azimuthDeg = az,
        mechanicalTiltDeg = tilt,
        electricalTiltDeg = eTilt,
        frontToBackRatioDb = 25.0,
        patternSource = PatternSource.DATASHEET,
    )

    private fun dir(az: Double, el: Double) = AntennaOrientation.direction(az, el)

    @Test
    fun boresightIsPeakAndHalfBeamwidthIsMinus3Db() {
        val p = AntennaPattern.of(sector())
        assertEquals(15.0, p.gainDbi(dir(0.0, 0.0)), 1e-9)
        assertEquals(12.0, p.gainDbi(dir(32.5, 0.0)), 1e-9)
        assertEquals(12.0, p.gainDbi(dir(-32.5, 0.0)), 1e-9)
        assertEquals(12.0, p.gainDbi(dir(0.0, 5.0)), 1e-9)
        assertEquals(12.0, p.gainDbi(dir(0.0, -5.0)), 1e-9)
        // No hard cutoff just past HPBW/2: 12·(40/65)² = 4.54 dB down.
        assertEquals(15.0 - 12.0 * (40.0 / 65.0) * (40.0 / 65.0), p.gainDbi(dir(40.0, 0.0)), 1e-9)
    }

    @Test
    fun backIsMinusFrontToBack() {
        val p = AntennaPattern.of(sector())
        assertEquals(15.0 - 25.0, p.gainDbi(dir(180.0, 0.0)), 1e-9)
    }

    @Test
    fun mechanicalAndElectricalTiltMoveThePeak() {
        val mech = AntennaPattern.of(sector(tilt = 8.0))
        assertEquals(15.0, mech.gainDbi(dir(0.0, -8.0)), 1e-9)
        assertTrue(mech.gainDbi(dir(0.0, 0.0)) < 15.0 - 7.0)
        val elec = AntennaPattern.of(sector(eTilt = 6.0))
        assertEquals(15.0, elec.gainDbi(dir(0.0, -6.0)), 1e-9)
        // Electrical tilt of an omni collinear is conical: the peak is at −6° in every azimuth.
        val col =
            AntennaPattern.of(
                AntennaProfile(
                    "c",
                    "collinear",
                    AntennaType.COLLINEAR,
                    915.0,
                    8.0,
                    verticalHpbwDeg = 15.0,
                    electricalTiltDeg = 6.0,
                    patternSource = PatternSource.DATASHEET,
                ),
            )
        for (az in listOf(0.0, 90.0, 200.0)) assertEquals(8.0, col.gainDbi(dir(az, -6.0)), 1e-9)
    }

    @Test
    fun rotationIsARealYawPitchNotAnElevationOffset() {
        val az = 135.0
        val tilt = 10.0
        val p = AntennaPattern.of(sector(az, tilt))
        val t = tilt * PI / 180
        val a = az * PI / 180
        val bore = p.orientation.toWorld(LocalDirection(0.0, 0.0))
        assertEquals(sin(a) * cos(t), bore.x, 1e-12)
        assertEquals(cos(a) * cos(t), bore.y, 1e-12)
        assertEquals(-sin(t), bore.z, 1e-12)
        assertEquals(15.0, p.gainDbi(bore), 1e-9)
        assertEquals(12.0, p.gainDbi(p.orientation.toWorld(LocalDirection(32.5, 0.0))), 1e-9)
        assertEquals(12.0, p.gainDbi(p.orientation.toWorld(LocalDirection(0.0, -5.0))), 1e-9)
        // 90° to the side of a downtilted antenna the horizon is at local elevation 0, not +tilt.
        val side = p.orientation.toLocal(dir(az + 90.0, 0.0))
        assertEquals(90.0, side.azimuthDeg, 1e-9)
        assertEquals(0.0, side.elevationDeg, 1e-9)
        assertEquals(15.0 - 12.0 * (90.0 / 65.0) * (90.0 / 65.0), p.gainDbi(dir(az + 90.0, 0.0)), 1e-9)
        // Round trip at an arbitrary direction.
        val l = LocalDirection(-71.0, 23.0)
        val back = p.orientation.toLocal(p.orientation.toWorld(l))
        assertEquals(l.azimuthDeg, back.azimuthDeg, 1e-9)
        assertEquals(l.elevationDeg, back.elevationDeg, 1e-9)
    }

    @Test
    fun halfWaveDipoleIsExact() {
        // Balanis §4.6: 2.15 dBi, HPBW 78° (−3.0 dB at ±39° elevation), −4.04 dB at 45°.
        val p =
            AntennaPattern.of(
                AntennaProfile(
                    "d",
                    "dipole",
                    AntennaType.DIPOLE,
                    915.0,
                    2.15,
                    patternSource = PatternSource.DEFAULT_ASSUMPTION,
                ),
            )
        assertEquals(2.15, p.gainDbi(dir(17.0, 0.0)), 1e-9)
        assertEquals(2.15 - 3.0, p.gainDbi(dir(0.0, 39.0)), 0.02)
        assertEquals(2.15 - 3.0, p.gainDbi(dir(250.0, -39.0)), 0.02)
        assertEquals(2.15 - 4.04, p.gainDbi(dir(0.0, 45.0)), 0.01)
        // McDonald's omni directivity recovers the dipole beamwidth from its gain.
        assertEquals(78.0, BeamwidthEstimate.omniVerticalHpbwDeg(2.15)!!, 0.2)
    }

    @Test
    fun necRadiationPatternTableParses() {
        val nec =
            """
            |                               - - - RADIATION PATTERNS - - -
            |
            |  - - ANGLES - -           - POWER GAINS -       - - - POLARIZATION - - -
            |  THETA      PHI       VERT.    HOR.    TOTAL      AXIAL     TILT  SENSE
            | DEGREES   DEGREES       DB       DB       DB      RATIO     DEG.
            |${necRows()}
            |
            |  AVERAGE POWER GAIN=  1.00
            """
                .trimMargin()
        val grid = PatternImport.parseNecRadiationPattern(nec)
        assertEquals(listOf(-180.0, -90.0, 0.0, 90.0), grid.azimuthsDeg)
        assertEquals(listOf(-90.0, -45.0, 0.0, 45.0, 90.0), grid.elevationsDeg)
        // −999.99 at the poles is floored 60 dB below the 6.0 dBi peak.
        assertEquals(6.0 - 60.0, grid.gainDb[0], 1e-9)
        val p =
            AntennaPattern.of(
                AntennaProfile(
                    "n",
                    "nec",
                    AntennaType.CUSTOM_MEASURED,
                    915.0,
                    6.0,
                    measuredPattern = MeasuredPattern(grid = grid),
                    patternSource = PatternSource.SIMULATED,
                ),
            )
        // NEC φ = 0 (+X) is boresight; φ = 90° (+Y, counter-clockwise) is local azimuth −90°.
        assertEquals(6.0, p.gainDbi(dir(0.0, 0.0)), 1e-9)
        assertEquals(0.0, p.gainDbi(dir(-90.0, 0.0)), 1e-9)
        assertEquals(-4.0, p.gainDbi(dir(180.0, 0.0)), 1e-9)
        // Bilinear: halfway between φ = 0 (6 dBi) and φ = 90° (0 dBi) on the horizon, and toward −1 dBi above it.
        assertEquals(3.0, p.gainDbi(dir(-45.0, 0.0)), 1e-9)
        assertEquals((6.0 + -1.0) / 2, p.gainDbi(dir(0.0, 22.5)), 1e-9)
    }

    /** θ = 0..180 step 45, φ = 0..270 step 90; TOTAL = front 6, sides 0/2, back −4 at the horizon, −1 off it. */
    private fun necRows(): String = buildString {
        for (theta in listOf(0, 45, 90, 135, 180)) {
            for (phi in listOf(0, 90, 180, 270)) {
                val total =
                    when {
                        theta == 0 || theta == 180 -> -999.99
                        theta != 90 -> -1.0
                        phi == 0 -> 6.0
                        phi == 90 -> 0.0
                        phi == 270 -> 2.0
                        else -> -4.0
                    }
                append("   $theta.00   $phi.00   $total  -999.99   $total   0.00000     0.00  LINEAR\n")
            }
        }
    }
}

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

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class AntennaType {
    OMNI,
    YAGI_UDA,
    DIPOLE,
    GROUND_PLANE,
    COLLINEAR,
    SECTOR,
    PATCH,
    CUSTOM_MEASURED,
    ;

    /** Horizontally omnidirectional families: the pattern depends on elevation only. */
    val isOmni: Boolean
        get() = this == OMNI || this == DIPOLE || this == GROUND_PLANE || this == COLLINEAR
}

@Serializable
enum class Polarization {
    VERTICAL,
    HORIZONTAL,
    SLANT_45,
    CIRCULAR_RIGHT,
    CIRCULAR_LEFT,
    UNKNOWN,
}

/** Where the antenna's pattern information came from. */
@Serializable
enum class PatternSource {
    /** Anechoic-chamber or range measurement. */
    MEASURED,

    /** Manufacturer datasheet (gain, beamwidths, FBR, pattern cuts). */
    DATASHEET,

    /** Numerical simulation, e.g. NEC2. */
    SIMULATED,

    /** Typed in by the user without a document behind it. */
    USER_PROVIDED,

    /** A library default for the antenna type, not specific to this antenna. */
    DEFAULT_ASSUMPTION,
}

/** One sample of a pattern cut: angle in degrees, gain in dB (dBi when absolute, dB below peak when relative). */
@Serializable
data class PatternPoint(@SerialName("angle_deg") val angleDeg: Double, @SerialName("gain_db") val gainDb: Double)

/**
 * A full azimuth × elevation gain table in the antenna's own frame. [azimuthsDeg] are local azimuths (0 = boresight,
 * positive clockwise seen from above, any order, wrapped to [-180, 180)), [elevationsDeg] local elevations (positive
 * up, −90..90). [gainDb] is row-major: `gainDb[iEl * azimuthsDeg.size + iAz]`.
 */
@Serializable
data class PatternGrid(
    @SerialName("azimuths_deg") val azimuthsDeg: List<Double>,
    @SerialName("elevations_deg") val elevationsDeg: List<Double>,
    @SerialName("gain_db") val gainDb: List<Double>,
) {
    init {
        require(gainDb.size == azimuthsDeg.size * elevationsDeg.size) {
            "grid has ${gainDb.size} gains for ${azimuthsDeg.size} × ${elevationsDeg.size} angles"
        }
    }
}

/**
 * A measured (or simulated) pattern. Either a [grid] (preferred, full 3D with side/back lobes), or the two principal
 * cuts: [horizontalCut] over local azimuth at boresight elevation and [verticalCut] over local elevation (−90..90) in
 * the boresight vertical plane.
 */
@Serializable
data class MeasuredPattern(
    @SerialName("horizontal_cut") val horizontalCut: List<PatternPoint>? = null,
    @SerialName("vertical_cut") val verticalCut: List<PatternPoint>? = null,
    val grid: PatternGrid? = null,
    /** True when the gains are dB relative to the peak (≤ 0); the profile's gain_dbi is then added. */
    @SerialName("values_are_relative") val valuesAreRelative: Boolean = false,
    /** True when the measurement already contains the electrical downtilt (it is then not applied again). */
    @SerialName("includes_electrical_tilt") val includesElectricalTilt: Boolean = true,
)

/**
 * An antenna as the product spec defines it. Angles in degrees: [azimuthDeg] compass bearing of boresight (from north,
 * clockwise), [mechanicalTiltDeg] and [electricalTiltDeg] positive = downtilt. Unknown beamwidths / FBR stay null;
 * [AntennaPattern] then infers what it must from the gain and says so in its notes.
 */
@Serializable
data class AntennaProfile(
    val id: String,
    val name: String,
    val type: AntennaType,
    @SerialName("frequency_mhz") val frequencyMHz: Double,
    @SerialName("gain_dbi") val gainDbi: Double,
    @SerialName("horizontal_hpbw_deg") val horizontalHpbwDeg: Double? = null,
    @SerialName("vertical_hpbw_deg") val verticalHpbwDeg: Double? = null,
    @SerialName("azimuth_deg") val azimuthDeg: Double = 0.0,
    @SerialName("mechanical_tilt_deg") val mechanicalTiltDeg: Double = 0.0,
    @SerialName("electrical_tilt_deg") val electricalTiltDeg: Double = 0.0,
    val polarization: Polarization = Polarization.UNKNOWN,
    @SerialName("front_to_back_ratio_db") val frontToBackRatioDb: Double? = null,
    @SerialName("maximum_attenuation_db") val maximumAttenuationDb: Double? = null,
    @SerialName("measured_pattern") val measuredPattern: MeasuredPattern? = null,
    @SerialName("pattern_source") val patternSource: PatternSource,
)

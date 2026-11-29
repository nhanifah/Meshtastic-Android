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
@file:Suppress("MagicNumber")

package org.meshtastic.core.rfsim.antenna

import org.meshtastic.core.rfsim.geo.Vec3
import org.meshtastic.core.rfsim.model.RadiationPattern
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * A [RadiationPattern] built from an [AntennaProfile]: the world ENU direction is rotated into the antenna frame
 * ([AntennaOrientation]: yaw = azimuth, pitch = mechanical downtilt), electrical downtilt is applied in that frame as a
 * conical elevation offset (θ' = θ + tilt_e, so an electrically tilted collinear tilts down in every azimuth), and the
 * [local] pattern is evaluated. [notes] lists every assumption made to build it (inferred beamwidths, default floors).
 */
class AntennaPattern
internal constructor(
    val profile: AntennaProfile,
    val orientation: AntennaOrientation,
    private val electricalTiltDeg: Double,
    private val local: LocalPattern,
    val notes: List<String>,
) : RadiationPattern {
    override fun gainDbi(directionEnu: Vec3): Double {
        val l = orientation.toLocal(directionEnu)
        return local.gainDbi(l.azimuthDeg, l.elevationDeg + electricalTiltDeg)
    }

    /** Gain at local angles (boresight frame, before electrical tilt), for pattern plots. */
    fun localGainDbi(azimuthDeg: Double, elevationDeg: Double): Double =
        local.gainDbi(azimuthDeg, elevationDeg + electricalTiltDeg)

    companion object {
        /**
         * Default floor Am when neither maximum_attenuation_db nor front_to_back_ratio_db is known: 25 dB, the value of
         * 3GPP TR 36.814 Table A.2.1.1-2. A default assumption, reported in [notes].
         */
        const val DEFAULT_MAX_ATTENUATION_DB = 25.0

        /** Numerical floor of the exact dipole nulls when no maximum attenuation is given. */
        const val DIPOLE_NULL_FLOOR_DB = 40.0

        fun of(profile: AntennaProfile): AntennaPattern {
            val notes = ArrayList<String>()
            val measured = profile.measuredPattern
            val local = if (measured != null) measuredLocal(profile, measured, notes) else parametric(profile, notes)
            val eTilt = if (measured != null && measured.includesElectricalTilt) 0.0 else profile.electricalTiltDeg
            val orientation = AntennaOrientation(profile.azimuthDeg, profile.mechanicalTiltDeg)
            return AntennaPattern(profile, orientation, eTilt, local, notes)
        }

        /** An ideal isotropic radiator (0 dBi everywhere), for tests and unknown-antenna placeholders the UI flags. */
        val ISOTROPIC: RadiationPattern = RadiationPattern { 0.0 }

        private fun maxAttenuation(p: AntennaProfile, notes: MutableList<String>): Double = p.maximumAttenuationDb
            ?: p.frontToBackRatioDb
            ?: DEFAULT_MAX_ATTENUATION_DB.also {
                notes += "maximum attenuation unknown: default Am = $it dB (3GPP TR 36.814)"
            }

        private fun measuredLocal(p: AntennaProfile, m: MeasuredPattern, notes: MutableList<String>): LocalPattern {
            val offset = if (m.valuesAreRelative) p.gainDbi else 0.0
            val h = m.horizontalCut
            val v = m.verticalCut
            return when {
                m.grid != null -> GridPattern(m.grid, offset)

                h != null && v != null -> {
                    notes += "3D pattern synthesized from two cuts (summing method)"
                    val measuredPeak = maxOf(h.maxOf { it.gainDb }, v.maxOf { it.gainDb })
                    val peak = if (m.valuesAreRelative) p.gainDbi else measuredPeak
                    CutSynthesisPattern(h, v, peak, p.maximumAttenuationDb)
                }

                else -> {
                    notes += "measured pattern has neither a grid nor both cuts: parametric model used"
                    parametric(p, notes)
                }
            }
        }

        private fun parametric(p: AntennaProfile, notes: MutableList<String>): LocalPattern = when {
            p.type == AntennaType.DIPOLE && p.verticalHpbwDeg == null ->
                HalfWaveDipolePattern(p.gainDbi, p.maximumAttenuationDb ?: DIPOLE_NULL_FLOOR_DB)

            p.type.isOmni -> {
                val vh =
                    p.verticalHpbwDeg
                        ?: BeamwidthEstimate.omniVerticalHpbwDeg(p.gainDbi)?.also {
                            notes += "vertical HPBW inferred from gain: ${round1(it)}° (McDonald omni directivity)"
                        }
                if (vh == null) {
                    notes += "gain too low to infer a vertical beamwidth: pattern taken as constant"
                    ConstantPattern(p.gainDbi)
                } else {
                    OmniPattern(p.gainDbi, vh, maxAttenuation(p, notes))
                }
            }

            else -> {
                if (p.type == AntennaType.CUSTOM_MEASURED) notes += "CUSTOM_MEASURED without a measured pattern"
                val (hh, vh) = directionalBeamwidths(p, notes)
                MainLobePattern(p.gainDbi, hh, vh, maxAttenuation(p, notes))
            }
        }

        private fun directionalBeamwidths(p: AntennaProfile, notes: MutableList<String>): Pair<Double, Double> {
            val h = p.horizontalHpbwDeg
            val v = p.verticalHpbwDeg
            if (h != null && v != null) return h to v
            val product = BeamwidthEstimate.krausBeamProductDeg2(p.gainDbi)
            val out =
                when {
                    h != null -> h to product / h
                    v != null -> product / v to v
                    else -> sqrt(product).let { it to it }
                }
            notes +=
                "beamwidth inferred from gain (Kraus D ≈ 41253/(θh·θv)): " +
                "h=${round1(out.first)}°, v=${round1(out.second)}°"
            return out
        }

        private fun round1(x: Double) = kotlin.math.round(x * 10) / 10
    }
}

/** Beamwidth ↔ directivity approximations, used only to fill a missing datasheet value (always noted). */
object BeamwidthEstimate {
    /**
     * Omnidirectional pattern, McDonald (1978) as given in Balanis, Antenna Theory, eq. (2-33a): D ≈ 101/(HPBW −
     * 0.0027·HPBW²), HPBW in degrees. Inverted for HPBW (smaller root). Gain is taken as directivity (100 %
     * efficiency). A half-wave dipole (2.15 dBi) gives 78°. Null when the gain is below the formula's minimum (~0.4
     * dBi).
     */
    fun omniVerticalHpbwDeg(gainDbi: Double): Double? {
        val d = 10.0.pow(gainDbi / 10.0)
        val disc = 1.0 - 4.0 * 0.0027 * 101.0 / d
        return if (disc < 0.0) null else (1.0 - sqrt(disc)) / (2.0 * 0.0027)
    }

    /** Kraus' directional approximation D ≈ 41253/(θh·θv) (Balanis eq. 2-26), returns θh·θv in deg². */
    fun krausBeamProductDeg2(gainDbi: Double): Double = 41_253.0 / 10.0.pow(gainDbi / 10.0)
}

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

package org.meshtastic.core.rfsim.engine

import kotlinx.serialization.Serializable
import org.meshtastic.core.rfsim.antenna.AntennaProfile
import org.meshtastic.core.rfsim.antenna.AntennaType
import org.meshtastic.core.rfsim.antenna.PatternSource
import org.meshtastic.core.rfsim.antenna.Polarization
import org.meshtastic.core.rfsim.calib.CalibrationTerm
import org.meshtastic.core.rfsim.calib.CalibrationTerms
import org.meshtastic.core.rfsim.model.Sourced
import org.meshtastic.core.rfsim.model.ValueSource
import kotlin.math.sqrt

/**
 * Loss of a receiver worn on or carried against a body (absorption plus pattern distortion), positive dB, as a prior:
 * [meanDb] with standard deviation [sigmaDb].
 */
@Serializable data class BodyLossPrior(val meanDb: Sourced<Double>, val sigmaDb: Double)

/**
 * Body-loss prior. Measured body loss of portable radios near 900 MHz is a few dB to over 10 dB depending on the
 * position on the body and the direction (e.g. Toftgård, Hornsleth & Andersen, "Effects on portable antennas of the
 * presence of a person", IEEE Trans. Antennas Propag. 41(6), 1993). The engine does not take a value from a table:
 * [DEFAULT] (6 dB ± 6 dB) is an order-of-magnitude **assumption** with a deliberately wide σ. A device in a bag against
 * a rider's torso can be shadowed by the body in some directions and not in others; that direction-dependent part is
 * not identifiable from range-test data without heading and stays in the shadowing σ.
 */
object BodyLoss {
    val DEFAULT = BodyLossPrior(Sourced(6.0, ValueSource.DEFAULT_ASSUMPTION, 0.2), 6.0)
}

/**
 * Prior for an unmeasured 7-element Yagi-Uda near 920 MHz. Viezbicke, "Yagi Antenna Design", NBS Technical Note 688
 * (1976, doi:10.6028/NBS.TN.688), gives optimized gains of 10.2 dBd (12.35 dBi) for a 1.2 λ boom and 9.2 dBd (11.35
 * dBi) for 0.8 λ; a 7-element design sits around 1.0–1.5 λ of boom (about 0.33–0.5 m at 920 MHz). NBS values are for
 * optimized element lengths over a ground screen; commercial antennas typically state less. Hence [GAIN_DBI] = 11 dBi
 * with σ [GAIN_SIGMA_DB] = 2.5 dB, a DEFAULT_ASSUMPTION. Beamwidths and front-to-back ratio are left unknown (null):
 * the antenna package infers the beam from the gain (Kraus) and uses its default floor, and says so in its notes.
 * Vertical polarization is an assumption (the receivers are vertical whips). The gain error enters calibration only
 * through the widened constant offset ([CalibrationPriors.terms] with `txGainSigmaDb = GAIN_SIGMA_DB`), never as a
 * measurement.
 */
object YagiPrior {
    const val GAIN_DBI = 11.0
    const val GAIN_SIGMA_DB = 2.5

    /** The profile for an unmeasured 7-element Yagi pointed at [azimuthDeg] (a parameter, never geocoded here). */
    fun sevenElement(frequencyMHz: Double, azimuthDeg: Double, downtiltDeg: Double = 0.0) = AntennaProfile(
        id = "yagi-7el-prior",
        name = "7-element Yagi-Uda (unmeasured; NBS TN 688 prior)",
        type = AntennaType.YAGI_UDA,
        frequencyMHz = frequencyMHz,
        gainDbi = GAIN_DBI,
        azimuthDeg = azimuthDeg,
        mechanicalTiltDeg = downtiltDeg,
        polarization = Polarization.VERTICAL,
        patternSource = PatternSource.DEFAULT_ASSUMPTION,
    )
}

/**
 * Calibration terms for a measurement campaign. The constant offset the data can identify is the sum of everything that
 * shifts every sample alike: RSSI reporting error, cable losses, the TX antenna gain (an EIRP offset), the RX antenna
 * gain and the body loss. A separate TX-gain term would be exactly collinear with it, hence not identifiable. So the
 * hardware-offset prior is widened, not duplicated: sd = √(sd_hw² + σ_body² + σ_txGain² + σ_rxGain²), mean 0 (the
 * physics already includes the body-loss prior mean through [ReceiverTemplate.bodyLoss]). Unknown antenna gains enter
 * only here, as prior σ, never as measurements. Bounds are widened by the same amount (±(20 + 3·extra σ) dB).
 */
object CalibrationPriors {
    fun terms(
        bodyLoss: BodyLossPrior? = null,
        txGainSigmaDb: Double = 0.0,
        rxGainSigmaDb: Double = 0.0,
        base: List<CalibrationTerm> = CalibrationTerms.DEFAULT,
    ): List<CalibrationTerm> {
        val extra2 =
            (bodyLoss?.sigmaDb ?: 0.0).let { it * it } + txGainSigmaDb * txGainSigmaDb + rxGainSigmaDb * rxGainSigmaDb
        if (extra2 <= 0.0) return base
        return base.map { t ->
            if (t.name != CalibrationTerms.HARDWARE_OFFSET_DB.name) {
                t
            } else {
                val bound = 3 * sqrt(extra2)
                t.copy(
                    name = OFFSET_NAME,
                    priorSd = sqrt(t.priorSd * t.priorSd + extra2),
                    lower = t.lower - bound,
                    upper = t.upper + bound,
                )
            }
        }
    }

    /** Name of the widened constant term (RSSI reporting + cables + TX/RX antenna gains + body). */
    const val OFFSET_NAME = "constantOffsetDb"
}

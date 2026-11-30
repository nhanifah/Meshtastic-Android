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
import org.meshtastic.core.rfsim.prop.P525
import kotlin.math.max

/**
 * Pre-registered physical plausibility rule for a received RSSI. Nothing between two antennas can deliver more than
 * free space along the shortest geometrically possible path (P.525; constructive two-ray interference can add at most
 * +6 dB, covered by the tolerance), so
 *
 * RSSI ≤ Pt + Gtx,max + Grx,max − FSPL(d_min) + tolerance, d_min = max(1 m, d − k·σ_GPS),
 *
 * with generous upper priors and no loss at all (0 dB cable, body and penetration loss). d is the horizontal geodesic
 * distance (a lower bound of the antenna separation whatever the uncertain heights are), σ_GPS the fix's reported
 * horizontal accuracy or [unknownGpsAccuracyM] when it is not reported. A measurement above the bound cannot come from
 * the stated geometry: the position, the antenna setup or the RSSI report is wrong. The rule has no distance cut-off;
 * only the bound decides.
 *
 * Defaults (all DEFAULT_ASSUMPTION, fixed before the rule was applied to any data, see `docs/engine.md`): Yagi ≤ 13 dBi
 * (2 dB above the 11 dBi NBS TN 688 prior of [YagiPrior]), whip/dipole ≤ 3 dBi (a λ/2 dipole is 2.15 dBi), other types
 * ≤ their stated gain + 3 dB; tolerance 6 dB (the +6 dB ceiling of two-ray constructive interference, |1 + Γ| ≤ 2,
 * which also covers a few dB of RSSI reporting error); k = 2 (the QC distance-mismatch factor); unknown accuracy 20 m
 * (the QC "poor accuracy" threshold).
 */
@Serializable
data class PhysicalBoundConfig(
    val yagiMaxGainDbi: Double = 13.0,
    val omniMaxGainDbi: Double = 3.0,
    val otherGainMarginDb: Double = 3.0,
    val rssiToleranceDb: Double = 6.0,
    val gpsAccuracyK: Double = 2.0,
    val unknownGpsAccuracyM: Double = 20.0,
    val minDistanceM: Double = 1.0,
) {
    /** Upper prior on an antenna's peak gain: by type, never below the profile's stated gain. */
    fun maxGainDbi(a: AntennaProfile): Double {
        val prior =
            when {
                a.type == AntennaType.YAGI_UDA -> yagiMaxGainDbi
                a.type.isOmni -> omniMaxGainDbi
                else -> a.gainDbi + otherGainMarginDb
            }
        return max(prior, a.gainDbi)
    }
}

enum class PhysicalBoundFlag {
    PLAUSIBLE,

    /** Received RSSI above the free-space line-of-sight upper bound: likely a position or setup error. */
    IMPLAUSIBLE_ABOVE_FREE_SPACE,
}

/** One check: the bound, the distance it used and how far the measurement is above it (positive = implausible). */
@Serializable
data class PhysicalBoundResult(val upperBoundDbm: Double, val minDistanceM: Double, val excessDb: Double) {
    val flag: PhysicalBoundFlag
        get() = if (excessDb > 0.0) PhysicalBoundFlag.IMPLAUSIBLE_ABOVE_FREE_SPACE else PhysicalBoundFlag.PLAUSIBLE
}

/** [PhysicalBoundConfig] applied to one link setup ([SimulationConfig]). */
class PhysicalBoundCheck(simulation: SimulationConfig, val config: PhysicalBoundConfig = PhysicalBoundConfig()) {
    private val eirpMaxDbm = simulation.transmitter.txPowerDbm + config.maxGainDbi(simulation.transmitter.antenna)
    private val rxMaxDbi = config.maxGainDbi(simulation.receiver.antenna)
    private val frequencyMHz = simulation.modem.frequencyMHz

    /** The bound for [measuredRssiDbm] at horizontal distance [distanceM]; null when there is no RSSI. */
    fun check(measuredRssiDbm: Double?, distanceM: Double, gpsAccuracyM: Double? = null): PhysicalBoundResult? {
        val rssi = measuredRssiDbm ?: return null
        val sigma = gpsAccuracyM ?: config.unknownGpsAccuracyM
        val dMin = max(config.minDistanceM, distanceM - config.gpsAccuracyK * sigma)
        val bound = eirpMaxDbm + rxMaxDbi - P525.fsplDb(dMin, frequencyMHz) + config.rssiToleranceDb
        return PhysicalBoundResult(bound, dMin, rssi - bound)
    }
}

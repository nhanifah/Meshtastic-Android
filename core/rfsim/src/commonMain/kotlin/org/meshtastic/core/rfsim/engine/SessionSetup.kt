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

import org.meshtastic.core.rfsim.antenna.AntennaProfile
import org.meshtastic.core.rfsim.antenna.AntennaType
import org.meshtastic.core.rfsim.antenna.PatternSource
import org.meshtastic.core.rfsim.antenna.Polarization
import org.meshtastic.core.rfsim.calib.CalibrationTerm
import org.meshtastic.core.rfsim.calib.SampleScope
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.Wgs84
import org.meshtastic.core.rfsim.ingest.MeasurementSession
import org.meshtastic.core.rfsim.lora.Chipset
import org.meshtastic.core.rfsim.lora.LoraPreset
import org.meshtastic.core.rfsim.model.VerticalDatum
import org.meshtastic.core.rfsim.prop.TerminalPlacement
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * The simulation setup of one measurement session, derived from its metadata only. Every value the metadata does not
 * state is a default assumption, listed in [assumptions] (and in the config's transmitter assumptions, so it reaches
 * every prediction's provenance); an [inferred] value is derived from the session's own data.
 *
 * [terms] are the calibration terms with the constant-offset prior widened by every unknown gain (TX power, TX and RX
 * antenna gain, body loss), so the calibration can absorb them; they are never treated as measurements.
 */
class SessionSetup(
    val config: SimulationConfig,
    val terms: List<CalibrationTerm>,
    val assumptions: List<String>,
    val inferred: List<String>,
)

/** Builds a [SessionSetup] from a [MeasurementSession]; see [build]. */
object SessionSetups {
    const val DEFAULT_TX_POWER_DBM = 20.0
    const val TX_POWER_SIGMA_DB = 3.0
    const val DEFAULT_OMNI_GAIN_DBI = 2.15
    const val OMNI_GAIN_SIGMA_DB = 3.0
    const val DEFAULT_TX_HEIGHT_AGL_M = 2.0
    const val DEFAULT_RX_HEIGHT_AGL_M = 1.5
    const val BODY_WORN_RX_HEIGHT_AGL_M = 1.0
    const val DEFAULT_FREQUENCY_MHZ = 915.0
    const val MIN_RADIUS_M = 2_000.0
    const val MAX_RADIUS_M = 20_000.0
    private const val RADIUS_MARGIN = 1.15
    private const val RADIUS_PAD_M = 500.0
    private const val RSSI_FLOOR_DBM = -140.0

    /**
     * Null when the session has no transmitter position. [observations] (the session's own, [IngestObservations.from])
     * set the radius (farthest observation, padded, clamped to [MIN_RADIUS_M]..[MAX_RADIUS_M]) and, for a directional
     * transmitter with no stated azimuth, the inferred boresight: the circular mean of the bearings of the direct
     * receptions, weighted by RSSI above −140 dBm.
     */
    @Suppress("LongMethod", "CyclomaticComplexMethod")
    fun build(
        session: MeasurementSession,
        observations: List<Observation>,
        mode: SimulationMode = SimulationMode.BALANCED,
        cellSizeM: Double? = null,
        seed: Long = 1L,
    ): SessionSetup? {
        val txPos = session.transmitter.position ?: return null
        val assumptions = mutableListOf<String>()
        val inferred = mutableListOf<String>()
        val txProfile = session.transmitter.profile
        val rxProfile = session.receiver.profile

        val frequency =
            session.modem.frequencyMhz
                ?: DEFAULT_FREQUENCY_MHZ.also { assumptions += "frequency $it MHz (not in the metadata)" }
        val preset =
            session.modem.presetName?.let { name -> LoraPreset.entries.firstOrNull { it.name.equals(name, true) } }
                ?: LoraPreset.LONG_FAST.also { assumptions += "modem preset ${it.name} (not in the metadata)" }

        var txGainSigma = 0.0
        val txPower =
            txProfile?.txPowerDbm
                ?: DEFAULT_TX_POWER_DBM.also {
                    assumptions += "TX power $it dBm (unknown, ±$TX_POWER_SIGMA_DB dB in the offset prior)"
                    txGainSigma = hypot(txGainSigma, TX_POWER_SIGMA_DB)
                }
        val txCable = txProfile?.cableLossDb ?: 0.0.also { assumptions += "TX cable loss 0 dB (unknown)" }

        val directional = txProfile?.antennaModel?.contains("yagi", ignoreCase = true) == true
        val txAntenna =
            if (directional) {
                val azimuth = boresight(txPos, observations)
                txGainSigma = hypot(txGainSigma, YagiPrior.GAIN_SIGMA_DB)
                assumptions += "TX Yagi gain ${YagiPrior.GAIN_DBI} dBi (prior, unmeasured)"
                if (azimuth != null) {
                    inferred += "TX Yagi azimuth ${azimuth.toInt()}° from the bearings of the direct receptions"
                } else {
                    assumptions += "TX Yagi azimuth 0° (no direct reception to infer it from)"
                }
                YagiPrior.sevenElement(frequency, azimuth ?: 0.0)
            } else {
                val gain = txProfile?.antennaGainDbi
                if (gain == null) {
                    assumptions += "TX antenna omni $DEFAULT_OMNI_GAIN_DBI dBi (unknown)"
                    txGainSigma = hypot(txGainSigma, OMNI_GAIN_SIGMA_DB)
                }
                omni("tx-omni", gain ?: DEFAULT_OMNI_GAIN_DBI, frequency, gain != null)
            }

        val altitude = session.transmitter.altitudeM
        val amsl =
            when (session.transmitter.altitudeDatum) {
                VerticalDatum.EGM96,
                VerticalDatum.EGM2008,
                -> altitude

                VerticalDatum.UNKNOWN ->
                    altitude?.also { assumptions += "TX altitude $it m taken as above mean sea level (datum unknown)" }

                VerticalDatum.WGS84_ELLIPSOID,
                VerticalDatum.GROUND_RELATIVE,
                -> null
            }
        val agl =
            txProfile?.antennaHeightAglM
                ?: (if (session.transmitter.altitudeDatum == VerticalDatum.GROUND_RELATIVE) altitude else null)
                ?: DEFAULT_TX_HEIGHT_AGL_M.also {
                    if (amsl == null) assumptions += "TX antenna $it m above ground (no height in the metadata)"
                }

        var rxGainSigma = 0.0
        val bodyWorn = session.receiver.bodyWorn == true
        val rxHeight =
            rxProfile?.antennaHeightAglM
                ?: (if (bodyWorn) BODY_WORN_RX_HEIGHT_AGL_M else DEFAULT_RX_HEIGHT_AGL_M).also {
                    assumptions += "RX antenna $it m above ground (unknown)"
                }
        val rxGain = rxProfile?.antennaGainDbi
        if (rxGain == null) {
            assumptions += "RX antenna omni $DEFAULT_OMNI_GAIN_DBI dBi (unknown)"
            rxGainSigma = OMNI_GAIN_SIGMA_DB
        }
        val rxCable = rxProfile?.cableLossDb ?: 0.0.also { assumptions += "RX cable loss 0 dB (unknown)" }
        val chipset = chipsetOf(rxProfile?.hardwareModel)
        val bodyLoss = if (bodyWorn) BodyLoss.DEFAULT else null
        bodyLoss?.let { assumptions += "body loss ${it.meanDb.value} ± ${it.sigmaDb} dB (prior)" }
        val outdoor = session.receiver.indoorOutdoor?.equals("outdoor", ignoreCase = true) == true

        val farthest = observations.maxOfOrNull { Wgs84.inverse(txPos, it.position).distanceM } ?: 0.0
        val radius = (farthest * RADIUS_MARGIN + RADIUS_PAD_M).coerceIn(MIN_RADIUS_M, MAX_RADIUS_M)

        val config =
            SimulationConfig(
                transmitter =
                TransmitterConfig(
                    id = session.transmitter.nodeId ?: "tx",
                    position = txPos,
                    heightAglM = agl,
                    heightAmslM = amsl,
                    antenna = txAntenna,
                    txPowerDbm = txPower,
                    cableLossDb = txCable,
                    assumptions = assumptions.toList() + inferred.map { "inferred: $it" },
                ),
                receiver =
                ReceiverTemplate(
                    heightAglM = rxHeight,
                    antenna = omni("rx-omni", rxGain ?: DEFAULT_OMNI_GAIN_DBI, frequency, rxGain != null),
                    cableLossDb = rxCable,
                    chipset = chipset,
                    bodyLoss = bodyLoss,
                    placement = if (outdoor) TerminalPlacement.OUTDOOR else TerminalPlacement.AUTO,
                ),
                modem = ModemConfig(frequencyMHz = frequency, preset = preset),
                radiusM = radius,
                mode = mode,
                cellSizeM = cellSizeM,
                reflectionOrder = minOf(1, mode.maxReflectionOrder),
                environment = session.environment.type,
                seed = seed,
            )
        val terms = CalibrationPriors.terms(bodyLoss, txGainSigma, rxGainSigma)
        return SessionSetup(config, terms, assumptions, inferred)
    }

    /** RSSI-weighted circular mean bearing TX → direct receptions, degrees; null without any. */
    internal fun boresight(tx: LatLon, observations: List<Observation>): Double? {
        var sx = 0.0
        var sy = 0.0
        val direct = observations.filter {
            it.scope == SampleScope.DIRECT_LINK && it.received == true && it.weight > 0.0
        }
        for (o in direct) {
            val rssi = o.measuredRssiDbm ?: continue
            val w = (rssi - RSSI_FLOOR_DBM).coerceAtLeast(0.0) * o.weight
            val b = Wgs84.inverse(tx, o.position).initialBearingDeg * PI / 180
            sx += w * sin(b)
            sy += w * cos(b)
        }
        if (sx == 0.0 && sy == 0.0) return null
        return (atan2(sx, sy) * 180 / PI + 360) % 360
    }

    private fun omni(id: String, gainDbi: Double, frequencyMHz: Double, stated: Boolean) = AntennaProfile(
        id = id,
        name = if (stated) "omni $gainDbi dBi (metadata)" else "omni $gainDbi dBi (assumed)",
        type = AntennaType.OMNI,
        frequencyMHz = frequencyMHz,
        gainDbi = gainDbi,
        polarization = Polarization.VERTICAL,
        patternSource = if (stated) PatternSource.USER_PROVIDED else PatternSource.DEFAULT_ASSUMPTION,
    )

    private fun chipsetOf(hardware: String?): Chipset {
        val h = hardware ?: return Chipset.UNKNOWN
        return Chipset.entries.firstOrNull { it != Chipset.UNKNOWN && h.contains(it.name, ignoreCase = true) }
            ?: Chipset.UNKNOWN
    }

    private fun hypot(a: Double, b: Double): Double = kotlin.math.sqrt(a * a + b * b)
}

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

package org.meshtastic.core.rfsim.lora

import kotlinx.serialization.Serializable
import org.meshtastic.core.rfsim.model.Sourced
import org.meshtastic.core.rfsim.model.ValueSource
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

@Serializable
enum class SensitivityBasis {
    /** A measurement of this radio supplied by the user. */
    MEASURED,

    /** Typical value from the chipset datasheet table. */
    DATASHEET,

    /** Noise floor + required SNR + implementation loss. */
    MODEL,
}

/** Receiver sensitivity with its basis and the model terms (always computed, for display). */
@Serializable
data class Sensitivity(
    val dbm: Double,
    val basis: SensitivityBasis,
    val source: String,
    val noiseFloorDbm: Double,
    val requiredSnrDb: Double,
    val implementationLossDb: Double,
)

/**
 * LoRa physical-layer formulas.
 *
 * Applicability: Semtech SX127x/SX126x class receivers, SF6–SF12. All powers are combined in mW.
 */
object LoraPhy {
    /** Thermal noise density kT₀ at T₀ = 290 K, dBm/Hz (−173.98, rounded as is conventional). */
    const val THERMAL_NOISE_DBM_HZ = -174.0

    /** Default receiver noise figure — an assumption, typical of SX126x/SX127x front ends with a short feed. */
    val DEFAULT_NOISE_FIGURE_DB: Sourced<Double> = Sourced.assumed(6.0)

    /**
     * Default implementation loss — an assumption. With NF = 6 dB it makes the model reproduce the SX1276 datasheet
     * sensitivities at 125/250 kHz, SF7–SF12, within 1.5 dB (see tests).
     */
    val DEFAULT_IMPLEMENTATION_LOSS_DB: Sourced<Double> = Sourced.assumed(1.0)

    /** Noise floor N = −174 + 10·log10(BW) + NF, dBm (BW in Hz). */
    fun noiseFloorDbm(bandwidthHz: Double, noiseFigureDb: Double): Double =
        THERMAL_NOISE_DBM_HZ + 10 * log10(bandwidthHz) + noiseFigureDb

    /**
     * LoRa demodulator SNR at sensitivity, dB: SF6 −5 … SF12 −20 in 2.5 dB steps (SX1276 LoRa modem, HopeRF
     * RFM95/96/97/98(W) datasheet §4.1.1.2 Table 59 "Range of Spreading Factors"). Applied to SX126x as an assumption
     * (same LoRa modulation); a verified chipset table would replace it.
     */
    fun requiredSnrDb(spreadingFactor: Int): Double {
        require(spreadingFactor in 6..12) { "SF $spreadingFactor" }
        return -5.0 - 2.5 * (spreadingFactor - 6)
    }

    /**
     * Sensitivity, preferring a user [measuredDbm], then a datasheet entry for [chipset] ([ChipsetSensitivity]), then
     * the model N + SNRreq + implementation loss. Bandwidth and SF always change it, so presets differ.
     */
    fun sensitivity(
        modulation: LoraModulation,
        noiseFigureDb: Double = DEFAULT_NOISE_FIGURE_DB.value ?: 6.0,
        implementationLossDb: Double = DEFAULT_IMPLEMENTATION_LOSS_DB.value ?: 1.0,
        chipset: Chipset = Chipset.UNKNOWN,
        measuredDbm: Double? = null,
    ): Sensitivity {
        val n = noiseFloorDbm(modulation.bandwidthHz, noiseFigureDb)
        val snr = requiredSnrDb(modulation.spreadingFactor)
        val datasheet = ChipsetSensitivity.datasheetDbm(chipset, modulation.bandwidthHz, modulation.spreadingFactor)
        val (dbm, basis, src) =
            when {
                measuredDbm != null -> Triple(measuredDbm, SensitivityBasis.MEASURED, "user measurement")

                datasheet != null ->
                    Triple(datasheet, SensitivityBasis.DATASHEET, ChipsetSensitivity.source(chipset).orEmpty())

                else -> Triple(n + snr + implementationLossDb, SensitivityBasis.MODEL, "−174+10log10(BW)+NF+SNRreq+IL")
            }
        return Sensitivity(dbm, basis, src, n, snr, implementationLossDb)
    }

    /** Symbol time Tsym = 2^SF / BW, milliseconds. */
    fun symbolTimeMs(m: LoraModulation): Double = 2.0.pow(m.spreadingFactor) / m.bandwidthHz * 1_000.0

    /**
     * Low-data-rate optimisation. Semtech mandates it when the symbol time exceeds 16 ms (SX1276 datasheet
     * RegModemConfig3 LowDataRateOptimize); RadioLib, which Meshtastic uses, enables it automatically at ≥ 16 ms.
     */
    fun ldroRequired(m: LoraModulation): Boolean = m.lowDataRateOptimize ?: (symbolTimeMs(m) >= 16.0)

    /**
     * Time on air, ms (Semtech AN1200.13 "LoRa Modem Designer's Guide" and SX1276 datasheet §4.1.1.7): Tpreamble =
     * (Npreamble + 4.25)·Tsym; Npayload = 8 + max(ceil((8·PL − 4·SF + 28 + 16·CRC − 20·IH) / (4·(SF − 2·DE)))·(CR + 4),
     * 0), PL payload bytes (PHY payload), CRC 1 when on, IH 1 for implicit header, DE 1 with LDRO, CR = denominator
     * − 4.
     */
    fun airtimeMs(m: LoraModulation, payloadBytes: Int): Double {
        val tSym = symbolTimeMs(m)
        val de = if (ldroRequired(m)) 1 else 0
        val ih = if (m.explicitHeader) 0 else 1
        val crc = if (m.crcOn) 1 else 0
        val num = 8.0 * payloadBytes - 4 * m.spreadingFactor + 28 + 16 * crc - 20 * ih
        val den = 4.0 * (m.spreadingFactor - 2 * de)
        val payloadSymbols = 8 + max(ceil(num / den) * m.codingRateDenominator, 0.0)
        return (m.preambleSymbols + 4.25) * tSym + payloadSymbols * tSym
    }

    /** SINR = S / (N + Σ I), all in mW, returned in dB. */
    fun sinrDb(signalDbm: Double, noiseFloorDbm: Double, interferersDbm: List<Double> = emptyList()): Double {
        val denom = dbmToMw(noiseFloorDbm) + interferersDbm.sumOf { dbmToMw(it) }
        return signalDbm - mwToDbm(denom)
    }

    /** Noise plus interference power, dBm (linear sum). */
    fun noisePlusInterferenceDbm(noiseFloorDbm: Double, interferersDbm: List<Double>): Double =
        mwToDbm(dbmToMw(noiseFloorDbm) + interferersDbm.sumOf { dbmToMw(it) })

    /**
     * Logistic reception probability 1 / (1 + exp(−(SINR − threshold)/width)). Threshold and width are model parameters
     * (defaults in [ReceptionModel] are assumptions until calibrated on range-test data).
     */
    fun logisticProbability(sinrDb: Double, thresholdDb: Double, widthDb: Double): Double =
        1.0 / (1.0 + exp(-(sinrDb - thresholdDb) / widthDb))
}

/**
 * How SINR maps to packet delivery. A measured [perCurve] takes precedence; otherwise a logistic with [thresholdDb]
 * (null → required SNR + implementation loss for the SF) and [widthDb].
 */
@Serializable
data class ReceptionModel(
    val thresholdDb: Sourced<Double>? = null,
    val widthDb: Sourced<Double> = Sourced.assumed(1.0),
    val implementationLossDb: Double = LoraPhy.DEFAULT_IMPLEMENTATION_LOSS_DB.value ?: 1.0,
    val perCurve: PerCurve? = null,
) {
    fun thresholdFor(m: LoraModulation): Sourced<Double> = thresholdDb
        ?: Sourced(
            LoraPhy.requiredSnrDb(m.spreadingFactor) + implementationLossDb,
            ValueSource.DEFAULT_ASSUMPTION,
            0.3,
        )

    fun probability(sinrDb: Double, m: LoraModulation): Double =
        probability(sinrDb, thresholdFor(m).value ?: LoraPhy.requiredSnrDb(m.spreadingFactor))

    /** As [probability] with the logistic centred on [fallbackThresholdDb] unless [thresholdDb] is set. */
    fun probability(sinrDb: Double, fallbackThresholdDb: Double): Double = perCurve?.let { 1.0 - it.perAt(sinrDb) }
        ?: LoraPhy.logisticProbability(sinrDb, thresholdDb?.value ?: fallbackThresholdDb, widthDb.value ?: 1.0)
}

/**
 * A measured packet-error-rate curve: (SNR dB, PER 0–1) points, linearly interpolated, clamped beyond the ends. PER
 * also depends on payload length; a curve is valid for the length it was measured with.
 */
@Serializable
data class PerCurve(val snrDb: List<Double>, val per: List<Double>) {
    init {
        require(snrDb.size == per.size && snrDb.size >= 2) { "need ≥ 2 matching points" }
        require(snrDb.zipWithNext().all { (a, b) -> b > a }) { "SNR must increase" }
        require(per.all { it in 0.0..1.0 }) { "PER in [0, 1]" }
    }

    fun perAt(snr: Double): Double {
        val i = snrDb.indexOfFirst { it >= snr }
        return when {
            i == 0 -> per.first()
            i < 0 -> per.last()
            else -> per[i - 1] + (per[i] - per[i - 1]) * (snr - snrDb[i - 1]) / (snrDb[i] - snrDb[i - 1])
        }
    }
}

internal fun dbmToMw(dbm: Double): Double = 10.0.pow(dbm / 10.0)

internal fun mwToDbm(mw: Double): Double = if (mw <= 0.0) Double.NEGATIVE_INFINITY else 10.0 * log10(mw)

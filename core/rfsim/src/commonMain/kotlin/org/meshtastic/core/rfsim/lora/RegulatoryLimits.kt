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

/** What a power limit is measured as. */
@Serializable
enum class PowerReference {
    CONDUCTED,
    EIRP,
    ERP,

    /** The source does not say (Meshtastic firmware's `powerLimit` is compared against the configured TX power). */
    UNSPECIFIED,
}

@Serializable
enum class LimitStatus {
    /** Value taken from the cited regulation text. Regulations change: re-check before relying on it. */
    REGULATION_CITED,

    /** Meshtastic firmware's region table: a software cap, not a statement of the law. */
    FIRMWARE_TABLE,

    /** No verified number: the user must configure it. */
    UNVERIFIED_DEFAULT,
    USER_PROVIDED,
}

/**
 * One regional limit. Null fields are unknown (never guessed). [maxBandwidthKhz] is the occupied/channel bandwidth
 * limit where the rule has one.
 */
@Serializable
data class RegulatoryLimit(
    val id: String,
    val description: String,
    val freqStartMhz: Double,
    val freqEndMhz: Double,
    val maxPowerDbm: Double?,
    val reference: PowerReference,
    val dutyCyclePercent: Double?,
    val maxBandwidthKhz: Double? = null,
    val status: LimitStatus,
    val source: String,
)

/** The built-in limits table. Users replace or extend it through [RegionalCompliance]'s constructor. */
object RegulatoryLimits {
    private const val FW = "Meshtastic firmware src/mesh/RadioInterface.cpp RDEF table (develop, retrieved 2026-11-29)"

    private fun fw(id: String, start: Double, end: Double, dutyPct: Double, powerDbm: Double) = RegulatoryLimit(
        id = "FW_$id",
        description = "Meshtastic firmware cap for region $id",
        freqStartMhz = start,
        freqEndMhz = end,
        maxPowerDbm = powerDbm,
        reference = PowerReference.UNSPECIFIED,
        dutyCyclePercent = dutyPct,
        status = LimitStatus.FIRMWARE_TABLE,
        source = FW,
    )

    val REGULATIONS: List<RegulatoryLimit> =
        listOf(
            RegulatoryLimit(
                "US_FCC_15_247_CONDUCTED",
                "USA 902–928 MHz, conducted output",
                902.0,
                928.0,
                30.0,
                PowerReference.CONDUCTED,
                null,
                status = LimitStatus.REGULATION_CITED,
                source =
                "47 CFR §15.247(b)(3): 1 W conducted. Whether a preset qualifies under §15.247 (digital " +
                    "modulation needs a ≥ 500 kHz 6-dB bandwidth, otherwise hopping rules apply) is not checked",
            ),
            RegulatoryLimit(
                "US_FCC_15_247_EIRP",
                "USA 902–928 MHz, EIRP (1 W + 6 dBi)",
                902.0,
                928.0,
                36.0,
                PowerReference.EIRP,
                null,
                status = LimitStatus.REGULATION_CITED,
                source = "47 CFR §15.247(b)(4): antenna gain above 6 dBi reduces the conducted limit dB for dB",
            ),
            RegulatoryLimit(
                "EU_868_H1_4",
                "EU 869.40–869.65 MHz",
                869.4,
                869.65,
                27.0,
                PowerReference.ERP,
                10.0,
                status = LimitStatus.REGULATION_CITED,
                source = "CEPT ERC Recommendation 70-03 Annex 1 (500 mW e.r.p., ≤ 10 % duty cycle)",
            ),
            RegulatoryLimit(
                "EU_433",
                "EU 433.05–434.79 MHz",
                433.05,
                434.79,
                10.0,
                PowerReference.ERP,
                10.0,
                status = LimitStatus.REGULATION_CITED,
                source = "CEPT ERC Recommendation 70-03 Annex 1 (10 mW e.r.p., ≤ 10 % duty cycle)",
            ),
            RegulatoryLimit(
                "AU_LIPD_915",
                "Australia 915–928 MHz",
                915.0,
                928.0,
                30.0,
                PowerReference.EIRP,
                null,
                status = LimitStatus.REGULATION_CITED,
                source = "ACMA Radiocommunications (Low Interference Potential Devices) Class Licence 2015 (1 W EIRP)",
            ),
            RegulatoryLimit(
                "ID_920_923",
                "Indonesia 920–923 MHz",
                920.0,
                923.0,
                null,
                PowerReference.EIRP,
                null,
                status = LimitStatus.UNVERIFIED_DEFAULT,
                source =
                "Unverified: enter the EIRP and bandwidth limits of the current Indonesian (Komdigi/SDPPI) " +
                    "regulation for 920–923 MHz",
            ),
        )

    /** Firmware region caps (power in dBm, duty cycle %), copied from the RDEF table. Amateur bands omitted. */
    val FIRMWARE: List<RegulatoryLimit> =
        listOf(
            fw("US", 902.0, 928.0, 100.0, 30.0),
            fw("EU_433", 433.0, 434.0, 10.0, 10.0),
            fw("EU_868", 869.4, 869.65, 10.0, 27.0),
            fw("EU_866", 865.6, 867.6, 2.5, 27.0),
            fw("CN", 470.0, 510.0, 100.0, 19.0),
            fw("JP", 920.5, 923.5, 100.0, 13.0),
            fw("ANZ", 915.0, 928.0, 100.0, 30.0),
            fw("ANZ_433", 433.05, 434.79, 100.0, 14.0),
            fw("RU", 868.7, 869.2, 100.0, 20.0),
            fw("KR", 920.0, 923.0, 100.0, 23.0),
            fw("TW", 920.0, 925.0, 100.0, 27.0),
            fw("TH", 920.0, 925.0, 10.0, 27.0),
            fw("IN", 865.0, 867.0, 100.0, 30.0),
            fw("NZ_865", 864.0, 868.0, 100.0, 36.0),
            fw("UA_433", 433.0, 434.7, 10.0, 10.0),
            fw("MY_433", 433.0, 435.0, 100.0, 20.0),
            fw("MY_919", 919.0, 924.0, 100.0, 27.0),
            fw("SG_923", 917.0, 925.0, 100.0, 20.0),
            fw("PH_433", 433.0, 434.7, 100.0, 10.0),
            fw("PH_868", 868.0, 869.4, 100.0, 14.0),
            fw("PH_915", 915.0, 918.0, 100.0, 24.0),
            fw("KZ_433", 433.075, 434.775, 100.0, 10.0),
            fw("KZ_863", 863.0, 868.0, 100.0, 30.0),
            fw("NP_865", 865.0, 868.0, 100.0, 30.0),
            fw("BR_902", 902.0, 907.5, 100.0, 30.0),
            fw("LORA_24", 2400.0, 2483.5, 100.0, 10.0),
        )

    val DEFAULT: List<RegulatoryLimit> = REGULATIONS + FIRMWARE
}

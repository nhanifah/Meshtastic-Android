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

@Serializable
enum class Chipset {
    SX1262,
    SX1268,
    SX1276,
    LR1110,
    UNKNOWN,
}

/**
 * Datasheet ("typical") receiver sensitivities, dBm, by (bandwidth Hz, SF). Only values read from a datasheet are here;
 * a missing entry returns null and [LoraPhy.sensitivity] falls back to the noise-floor model.
 *
 * SX1276 (862–1020 MHz band, highest LNA gain, LNA boost, split RX/TX path): RFS_L62 / RFS_L125 / RFS_L250 / RFS_L500,
 * HopeRF RFM95/96/97/98(W) datasheet Table 56 "Electrical specifications: LoRa mode" (an SX1276-based module; the
 * values are the SX1276 radio's). Entries the sheet marks "TBC" (SF11/SF12 at 500 kHz, all of 10.4 kHz) are omitted.
 *
 * SX1262, SX1268 and LR1110: not included — their datasheet tables could not be read and verified for this build, so
 * these chipsets use the model. Supply measured values through [LoraPhy.sensitivity]'s `measuredDbm` instead.
 */
object ChipsetSensitivity {
    private val SX1276: Map<Double, Map<Int, Double>> =
        mapOf(
            62_500.0 to
                mapOf(6 to -121.0, 7 to -126.0, 8 to -129.0, 9 to -132.0, 10 to -135.0, 11 to -137.0, 12 to -139.0),
            125_000.0 to
                mapOf(6 to -118.0, 7 to -123.0, 8 to -126.0, 9 to -129.0, 10 to -132.0, 11 to -133.0, 12 to -136.0),
            250_000.0 to
                mapOf(6 to -115.0, 7 to -120.0, 8 to -123.0, 9 to -125.0, 10 to -128.0, 11 to -130.0, 12 to -133.0),
            500_000.0 to mapOf(6 to -111.0, 7 to -116.0, 8 to -119.0, 9 to -122.0, 10 to -125.0),
        )

    const val SX1276_SOURCE = "HopeRF RFM95/96/97/98(W) datasheet Table 56 (SX1276, 862–1020 MHz, LNA boost)"

    /** Datasheet sensitivity, or null when this chipset/bandwidth/SF has no verified entry. */
    fun datasheetDbm(chipset: Chipset, bandwidthHz: Double, spreadingFactor: Int): Double? = when (chipset) {
        Chipset.SX1276 -> SX1276[bandwidthHz]?.get(spreadingFactor)

        Chipset.SX1262,
        Chipset.SX1268,
        Chipset.LR1110,
        Chipset.UNKNOWN,
        -> null
    }

    fun source(chipset: Chipset): String? = if (chipset == Chipset.SX1276) SX1276_SOURCE else null
}

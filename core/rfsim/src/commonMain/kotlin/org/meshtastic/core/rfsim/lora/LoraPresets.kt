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

/** A firmware version for preset availability, compared numerically (major.minor.patch). */
@Serializable
data class FirmwareVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<FirmwareVersion> {
    override fun compareTo(other: FirmwareVersion): Int =
        compareValuesBy(this, other, FirmwareVersion::major, FirmwareVersion::minor, FirmwareVersion::patch)

    override fun toString() = "$major.$minor.$patch"

    companion object {
        /** Parses "2.7.17" (anything after a dash or the third number is ignored); null when unparseable. */
        fun parse(s: String): FirmwareVersion? {
            val parts = s.trim().removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() }
            val major = parts.getOrNull(0)
            val minor = parts.getOrNull(1)
            val patch = parts.getOrNull(2)
            return if (major != null && minor != null && patch != null) FirmwareVersion(major, minor, patch) else null
        }
    }
}

/**
 * LoRa modulation of one transmission. [codingRateDenominator] is 5..8 for CR 4/5..4/8. Defaults follow Meshtastic
 * firmware: 16-symbol preamble (`preambleLengthDefault`, src/mesh/RadioInterface.h), explicit header, CRC on.
 * [lowDataRateOptimize] null means "the firmware/RadioLib automatic rule" ([LoraPhy.ldroRequired]).
 */
@Serializable
data class LoraModulation(
    val spreadingFactor: Int,
    val bandwidthHz: Double,
    val codingRateDenominator: Int,
    val preambleSymbols: Int = LoraPresets.PREAMBLE_SYMBOLS,
    val explicitHeader: Boolean = true,
    val crcOn: Boolean = true,
    val lowDataRateOptimize: Boolean? = null,
) {
    init {
        require(spreadingFactor in 6..12) { "SF $spreadingFactor: only SF6–SF12 have a cited demodulator SNR" }
        require(codingRateDenominator in 5..8) { "CR 4/$codingRateDenominator" }
        require(bandwidthHz > 0) { "bandwidth" }
    }
}

/**
 * Meshtastic modem presets, copied from firmware `modemPresetToParams` (src/mesh/MeshRadio.h, develop, retrieved
 * 2026-11-29) and the app's `ChannelOption` table (core/model ChannelOption.kt, same values). Bandwidth in kHz for the
 * sub-GHz bands; [wideBandwidthKhz] is the LORA_24 (2.4 GHz, `wideLora`) value, null where firmware uses a fixed
 * bandwidth. [minFirmware]/[removedInFirmware] bound the releases whose preset table has the entry (firmware#8985 added
 * LONG_TURBO in 2.7.17; firmware#6486 removed VERY_LONG_SLOW in 2.6.5; firmware#10120 added LITE/NARROW/TINY/
 * MEDIUM_TURBO in 2.8.0). Firmware silently falls back to LONG_FAST for a preset its table lacks.
 */
@Serializable
enum class LoraPreset(
    val spreadingFactor: Int,
    val bandwidthKhz: Double,
    val codingRateDenominator: Int,
    val wideBandwidthKhz: Double?,
    val minFirmware: FirmwareVersion? = null,
    val removedInFirmware: FirmwareVersion? = null,
) {
    VERY_LONG_SLOW(12, 62.5, 8, null, removedInFirmware = FirmwareVersion(2, 6, 5)),
    LONG_TURBO(11, 500.0, 8, 1625.0, minFirmware = FirmwareVersion(2, 7, 17)),
    LONG_FAST(11, 250.0, 5, 812.5),
    LONG_MODERATE(11, 125.0, 8, 406.25),
    LONG_SLOW(12, 125.0, 8, 406.25),
    MEDIUM_FAST(9, 250.0, 5, 812.5),
    MEDIUM_SLOW(10, 250.0, 5, 812.5),
    MEDIUM_TURBO(9, 500.0, 5, 1625.0, minFirmware = FirmwareVersion(2, 8, 0)),
    SHORT_FAST(7, 250.0, 5, 812.5),
    SHORT_SLOW(8, 250.0, 5, 812.5),
    SHORT_TURBO(7, 500.0, 5, 1625.0),
    LITE_FAST(9, 125.0, 5, null, minFirmware = FirmwareVersion(2, 8, 0)),
    LITE_SLOW(10, 125.0, 5, null, minFirmware = FirmwareVersion(2, 8, 0)),
    NARROW_FAST(7, 62.5, 6, null, minFirmware = FirmwareVersion(2, 8, 0)),
    NARROW_SLOW(8, 62.5, 6, null, minFirmware = FirmwareVersion(2, 8, 0)),
    TINY_FAST(7, 15.625, 5, null, minFirmware = FirmwareVersion(2, 8, 0)),
    TINY_SLOW(8, 15.625, 6, null, minFirmware = FirmwareVersion(2, 8, 0)),
    ;

    /** True when firmware [fw] has this preset in its table; unknown firmware → true (cannot exclude). */
    fun availableIn(fw: FirmwareVersion?): Boolean = fw == null ||
        ((minFirmware == null || fw >= minFirmware) && (removedInFirmware == null || fw < removedInFirmware))
}

object LoraPresets {
    /** Meshtastic `preambleLengthDefault` (src/mesh/RadioInterface.h). */
    const val PREAMBLE_SYMBOLS = 16

    /** Meshtastic `wideLoraPreambleLengthDefault` for the 2.4 GHz band. */
    const val WIDE_LORA_PREAMBLE_SYMBOLS = 12

    /** Presets the given firmware supports (all when unknown). */
    fun available(fw: FirmwareVersion?): List<LoraPreset> = LoraPreset.entries.filter { it.availableIn(fw) }

    /**
     * Modulation of [preset]. [wideLora] selects the 2.4 GHz (LORA_24) bandwidth and preamble; presets with a fixed
     * bandwidth keep it. A [codingRateOverride] (Meshtastic `coding_rate`) applies only when it raises the preset's
     * coding rate, as in firmware.
     */
    fun modulation(preset: LoraPreset, wideLora: Boolean = false, codingRateOverride: Int = 0): LoraModulation {
        val bwKhz = if (wideLora) preset.wideBandwidthKhz ?: preset.bandwidthKhz else preset.bandwidthKhz
        val cr =
            if (codingRateOverride in (preset.codingRateDenominator + 1)..8) {
                codingRateOverride
            } else {
                preset.codingRateDenominator
            }
        return LoraModulation(
            spreadingFactor = preset.spreadingFactor,
            bandwidthHz = bwKhz * 1_000.0,
            codingRateDenominator = cr,
            preambleSymbols = if (wideLora) WIDE_LORA_PREAMBLE_SYMBOLS else PREAMBLE_SYMBOLS,
        )
    }
}

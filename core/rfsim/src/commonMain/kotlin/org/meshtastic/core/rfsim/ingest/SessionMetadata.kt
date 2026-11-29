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
package org.meshtastic.core.rfsim.ingest

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.meshtastic.core.rfsim.model.EnvironmentType
import org.meshtastic.core.rfsim.model.ValueSource

/** Analyses that need session metadata; a [MetadataGap] lists which of them it blocks. */
@Serializable
enum class Analysis {
    CALCULATED_DISTANCE,
    BEARING_SECTORS,
    DISTANCE_QC,
    CALIBRATION,
    LINK_BUDGET,
    TERRAIN_PROFILE,
    SENSITIVITY_MODEL,
    PATH_PREDICTION,
    DIRECT_LINK_PDR,
    ENVIRONMENT_BREAKDOWN,
    TRANSMITTER_ATTRIBUTION,
    TIME_BASED_LOSS_CHECK,
}

/** A missing metadata field and what it prevents. */
@Serializable data class MetadataGap(val path: String, val blocks: List<Analysis>, val message: String)

@Serializable
data class MetadataCompleteness(val gaps: List<MetadataGap>, val checkedFields: Int) {
    /** Fraction (0–1) of checked fields that are known. */
    val score: Double
        get() = if (checkedFields == 0) 1.0 else 1.0 - gaps.size.toDouble() / checkedFields

    fun blocks(analysis: Analysis): Boolean = gaps.any { analysis in it.blocks }
}

/** Raw values as read from a Meshtastic radio's config (`Config.LoRaConfig`, `DeviceMetadata`), before mapping. */
data class DeviceConfigValues(
    val nodeId: String? = null,
    val hardwareModel: String? = null,
    val firmwareVersion: String? = null,
    /** `LoRaConfig.region` name, e.g. `EU_868`; `UNSET` means none. */
    val region: String? = null,
    /** `LoRaConfig.modem_preset` name, e.g. `LONG_FAST`. */
    val modemPresetName: String? = null,
    /** `LoRaConfig.tx_power`; firmware treats 0 as "regional default", which is not a known power. */
    val txPowerDbm: Int? = null,
    val hopLimit: Int? = null,
    /** `LoRaConfig.override_frequency`; 0 means the channel's computed frequency (unknown here). */
    val overrideFrequencyMhz: Double? = null,
    val channelName: String? = null,
)

/** Which end of the link a device config belongs to. */
enum class StationRole {
    TRANSMITTER,
    RECEIVER,
}

/** Session metadata helpers: device-config mapping, completeness check, JSON export/import. */
object SessionMetadata {
    const val ORIGIN_DEVICE_CONFIG = "device-config"
    private const val DEVICE_CONFIG_CONFIDENCE = 0.95

    val json: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    fun toJson(session: MeasurementSession): String = json.encodeToString(MeasurementSession.serializer(), session)

    fun fromJson(text: String): MeasurementSession = json.decodeFromString(MeasurementSession.serializer(), text)

    /**
     * Copies device-config [values] into [session] for the station in [role] and the shared modem block. Values read
     * from the radio's own config are [ValueSource.MEASURED] (they are the radio's actual setting, not a guess) with
     * origin [ORIGIN_DEVICE_CONFIG]. Sentinels are not copied: region `UNSET`, tx power 0, override frequency 0.
     */
    fun applyDeviceConfig(
        session: MeasurementSession,
        values: DeviceConfigValues,
        role: StationRole,
    ): MeasurementSession {
        val prefix = if (role == StationRole.TRANSMITTER) "transmitter" else "receiver"
        val station = if (role == StationRole.TRANSMITTER) session.transmitter else session.receiver
        val profile = station.profile ?: DeviceProfile(profileId = values.nodeId ?: prefix)
        val txPower = values.txPowerDbm?.takeIf { it > 0 }?.toDouble()
        val newProfile =
            profile.copy(
                hardwareModel = values.hardwareModel ?: profile.hardwareModel,
                firmwareVersion = values.firmwareVersion ?: profile.firmwareVersion,
                txPowerDbm = txPower ?: profile.txPowerDbm,
            )
        val newStation = station.copy(nodeId = values.nodeId ?: station.nodeId, profile = newProfile)
        val modem = session.modem
        val region = values.region?.takeIf { it.isNotBlank() && it != "UNSET" }
        val freq = values.overrideFrequencyMhz?.takeIf { it > 0.0 }
        var out =
            session.copy(
                transmitter = if (role == StationRole.TRANSMITTER) newStation else session.transmitter,
                receiver = if (role == StationRole.RECEIVER) newStation else session.receiver,
                modem =
                modem.copy(
                    region = region ?: modem.region,
                    presetName = values.modemPresetName ?: modem.presetName,
                    hopLimit = values.hopLimit ?: modem.hopLimit,
                    frequencyMhz = freq ?: modem.frequencyMhz,
                    channelName = values.channelName ?: modem.channelName,
                ),
            )
        val set =
            listOf(
                "$prefix.nodeId" to values.nodeId,
                "$prefix.profile.hardwareModel" to values.hardwareModel,
                "$prefix.profile.firmwareVersion" to values.firmwareVersion,
                "$prefix.profile.txPowerDbm" to txPower,
                MetadataPaths.REGION to region,
                MetadataPaths.PRESET to values.modemPresetName,
                MetadataPaths.HOP_LIMIT to values.hopLimit,
                MetadataPaths.FREQUENCY to freq,
            )
        set.filter { it.second != null }
            .forEach { (path, _) ->
                out = out.withProvenance(path, ValueSource.MEASURED, DEVICE_CONFIG_CONFIDENCE, ORIGIN_DEVICE_CONFIG)
            }
        return out
    }

    /** Lists what is missing from [session] (null session: everything) and which analyses each gap blocks. */
    fun completeness(session: MeasurementSession?): MetadataCompleteness {
        val s = session ?: MeasurementSession(sessionId = "")
        val tx = s.transmitter
        val checks =
            listOf(
                Triple(MetadataPaths.TX_POSITION, tx.position != null, TX_POSITION_BLOCKS),
                Triple(MetadataPaths.TX_NODE_ID, tx.nodeId != null, listOf(Analysis.TRANSMITTER_ATTRIBUTION)),
                Triple(MetadataPaths.TX_ALTITUDE, tx.altitudeM != null, HEIGHT_BLOCKS),
                Triple(MetadataPaths.TX_ANTENNA_HEIGHT, tx.profile?.antennaHeightAglM != null, HEIGHT_BLOCKS),
                Triple(MetadataPaths.RX_ANTENNA_HEIGHT, s.receiver.profile?.antennaHeightAglM != null, HEIGHT_BLOCKS),
                Triple(MetadataPaths.TX_POWER, tx.profile?.txPowerDbm != null, BUDGET_BLOCKS),
                Triple(MetadataPaths.TX_ANTENNA_GAIN, tx.profile?.antennaGainDbi != null, BUDGET_BLOCKS),
                Triple(MetadataPaths.RX_ANTENNA_GAIN, s.receiver.profile?.antennaGainDbi != null, BUDGET_BLOCKS),
                Triple(MetadataPaths.PRESET, s.modem.presetName != null, PRESET_BLOCKS),
                Triple(MetadataPaths.REGION, s.modem.region != null || s.modem.frequencyMhz != null, PRESET_BLOCKS),
                Triple(MetadataPaths.HOP_LIMIT, s.modem.hopLimit != null, listOf(Analysis.DIRECT_LINK_PDR)),
                Triple(MetadataPaths.ENVIRONMENT, s.environment.type != EnvironmentType.UNKNOWN, ENV_BLOCKS),
                Triple(MetadataPaths.BEACON_INTERVAL, s.beaconIntervalSec != null, INTERVAL_BLOCKS),
            )
        val gaps =
            checks
                .filter { !it.second }
                .map { (path, _, blocks) ->
                    MetadataGap(path, blocks, "$path unknown: blocks ${blocks.joinToString { it.name.lowercase() }}")
                }
        return MetadataCompleteness(gaps, checks.size)
    }

    private val TX_POSITION_BLOCKS =
        listOf(
            Analysis.CALCULATED_DISTANCE,
            Analysis.BEARING_SECTORS,
            Analysis.DISTANCE_QC,
            Analysis.CALIBRATION,
            Analysis.PATH_PREDICTION,
        )
    private val HEIGHT_BLOCKS = listOf(Analysis.TERRAIN_PROFILE, Analysis.PATH_PREDICTION)
    private val BUDGET_BLOCKS = listOf(Analysis.LINK_BUDGET, Analysis.CALIBRATION)
    private val PRESET_BLOCKS = listOf(Analysis.SENSITIVITY_MODEL, Analysis.PATH_PREDICTION, Analysis.LINK_BUDGET)
    private val ENV_BLOCKS = listOf(Analysis.ENVIRONMENT_BREAKDOWN)
    private val INTERVAL_BLOCKS = listOf(Analysis.TIME_BASED_LOSS_CHECK)
}

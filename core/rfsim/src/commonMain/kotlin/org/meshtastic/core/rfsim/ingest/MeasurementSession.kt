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
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.model.EnvironmentType
import org.meshtastic.core.rfsim.model.ValueSource
import org.meshtastic.core.rfsim.model.VerticalDatum

/**
 * A radio as configured for a test: reusable across sessions (save it once, attach it to every run). All values are
 * nullable: unknown stays unknown. Gains in dBi, losses as positive dB, heights in metres above ground.
 */
@Serializable
data class DeviceProfile(
    val profileId: String,
    val name: String? = null,
    val hardwareModel: String? = null,
    val firmwareVersion: String? = null,
    val txPowerDbm: Double? = null,
    val antennaGainDbi: Double? = null,
    val antennaModel: String? = null,
    val cableLossDb: Double? = null,
    val antennaHeightAglM: Double? = null,
)

/** One end of the link. [position] / [altitudeM] are the antenna's, when known (a phone fix is not the antenna). */
@Serializable
data class StationInfo(
    val nodeId: String? = null,
    val nodeName: String? = null,
    val position: LatLon? = null,
    val altitudeM: Double? = null,
    val altitudeDatum: VerticalDatum = VerticalDatum.UNKNOWN,
    val stationary: Boolean? = null,
    val profile: DeviceProfile? = null,
    /** Id of an `antenna.AntennaProfile` (pattern + orientation) used at this station, when known. */
    val antennaProfileId: String? = null,
    /** Free-text pointing target as the user stated it (e.g. "toward Kemanggisan"); resolved to an azimuth later. */
    val antennaPointingTarget: String? = null,
    /** How the antenna is mounted: mast, rooftop, handheld, body-worn bag... */
    val mounting: String? = null,
    /** True when the radio is carried against a person's body: expect body loss and pattern distortion. */
    val bodyWorn: Boolean? = null,
    /** Walking, bicycle, motorcycle, car, stationary... */
    val mobilityType: String? = null,
    /** User-stated typical speed, km/h. Never used to invent timestamps. */
    val typicalSpeedKmh: Double? = null,
    val indoorOutdoor: String? = null,
    /**
     * True when this (receiving) station began and/or ended the session at the transmitter's site, e.g. carried through
     * the transmitter's building and its elevator before riding off. Its leading and trailing records near the
     * transmitter are then not propagation samples and are flagged [QcFlag.AT_TRANSMITTER_SITE]. User metadata.
     */
    val startsOrEndsAtTransmitterSite: Boolean? = null,
)

/** LoRa modem settings shared by both ends. Frequencies in MHz, bandwidth in kHz. */
@Serializable
data class ModemInfo(
    val region: String? = null,
    val presetName: String? = null,
    val frequencyMhz: Double? = null,
    val bandwidthKhz: Double? = null,
    val spreadingFactor: Int? = null,
    val codingRate: String? = null,
    val hopLimit: Int? = null,
    val channelName: String? = null,
)

@Serializable
data class EnvironmentInfo(
    val type: EnvironmentType = EnvironmentType.UNKNOWN,
    val description: String? = null,
    val weather: String? = null,
)

/**
 * A user's statement that every received beacon came over the direct link (single sender, no other node could relay, or
 * hop limit 0). Off by default. With it, RECEIVED rows whose hops are unknown become DIRECT_CANDIDATE with [confidence]
 * as observation confidence and flag DIRECT_BY_DECLARATION; an explicit hops > 0 still wins.
 */
@Serializable
data class DirectLinkDeclaration(
    val reason: String,
    val confidence: Double = 0.5,
    val source: ValueSource = ValueSource.USER_PROVIDED,
)

/** How the `hops` column was derived. The native app writes `hop_start − hop_limit`, null when hop_start == 0. */
@Serializable
enum class HopSemantics {
    HOP_START_MINUS_HOP_LIMIT,
    UNKNOWN,
}

/**
 * Metadata of one recorded range-test session: who sent, who received, with which modem settings, where.
 *
 * Every field path that is set (e.g. `transmitter.position`, `modem.presetName`) should have an entry in
 * [metadataProvenance] ([ValueSource]: measured / user-provided / inferred / default / unknown), [metadataConfidence]
 * (0–1) and optionally [metadataOrigin] (a free label such as `device-config`, `csv`, `user`). A path with no entry is
 * reported as [ValueSource.UNKNOWN]. Serialized to JSON beside the raw file so an analysis can be reproduced.
 */
@Serializable
data class MeasurementSession(
    val sessionId: String,
    val name: String? = null,
    val transmitter: StationInfo = StationInfo(),
    val receiver: StationInfo = StationInfo(),
    val modem: ModemInfo = ModemInfo(),
    val environment: EnvironmentInfo = EnvironmentInfo(),
    val hopSemantics: HopSemantics = HopSemantics.HOP_START_MINUS_HOP_LIMIT,
    /** User-provided override: all receptions are direct. Null (default) = no such assumption. */
    val directLinkDeclaration: DirectLinkDeclaration? = null,
    val metadataProvenance: Map<String, ValueSource> = emptyMap(),
    val metadataConfidence: Map<String, Double> = emptyMap(),
    val metadataOrigin: Map<String, String> = emptyMap(),
    /** Sender's interval between beacons, seconds, when known (enables time-based loss checks). */
    val beaconIntervalSec: Double? = null,
    val notes: String? = null,
) {
    fun provenanceOf(path: String): ValueSource = metadataProvenance[path] ?: ValueSource.UNKNOWN

    fun confidenceOf(path: String): Double = metadataConfidence[path] ?: 0.0

    /** Returns a copy with [path] marked as coming from [source] with [confidence] and [origin]. */
    fun withProvenance(
        path: String,
        source: ValueSource,
        confidence: Double,
        origin: String? = null,
    ): MeasurementSession = copy(
        metadataProvenance = metadataProvenance + (path to source),
        metadataConfidence = metadataConfidence + (path to confidence),
        metadataOrigin = if (origin == null) metadataOrigin else metadataOrigin + (path to origin),
    )
}

/** Field paths used as keys in the provenance maps. */
object MetadataPaths {
    const val TX_NODE_ID = "transmitter.nodeId"
    const val TX_POSITION = "transmitter.position"
    const val TX_ALTITUDE = "transmitter.altitudeM"
    const val TX_POWER = "transmitter.profile.txPowerDbm"
    const val TX_ANTENNA_GAIN = "transmitter.profile.antennaGainDbi"
    const val TX_ANTENNA_HEIGHT = "transmitter.profile.antennaHeightAglM"
    const val TX_FIRMWARE = "transmitter.profile.firmwareVersion"
    const val RX_NODE_ID = "receiver.nodeId"
    const val RX_ANTENNA_GAIN = "receiver.profile.antennaGainDbi"
    const val RX_ANTENNA_HEIGHT = "receiver.profile.antennaHeightAglM"
    const val RX_FIRMWARE = "receiver.profile.firmwareVersion"
    const val REGION = "modem.region"
    const val PRESET = "modem.presetName"
    const val FREQUENCY = "modem.frequencyMhz"
    const val HOP_LIMIT = "modem.hopLimit"
    const val ENVIRONMENT = "environment.type"
    const val BEACON_INTERVAL = "beaconIntervalSec"
}

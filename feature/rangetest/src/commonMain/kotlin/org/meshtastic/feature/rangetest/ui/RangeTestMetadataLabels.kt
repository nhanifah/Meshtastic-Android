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
package org.meshtastic.feature.rangetest.ui

import org.jetbrains.compose.resources.StringResource
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.range_test_env_coastal
import org.meshtastic.core.resources.range_test_env_dense_urban
import org.meshtastic.core.resources.range_test_env_forest
import org.meshtastic.core.resources.range_test_env_mountainous
import org.meshtastic.core.resources.range_test_env_rural
import org.meshtastic.core.resources.range_test_env_suburban
import org.meshtastic.core.resources.range_test_env_urban
import org.meshtastic.core.resources.range_test_meta_altitude
import org.meshtastic.core.resources.range_test_meta_antenna_gain
import org.meshtastic.core.resources.range_test_meta_antenna_height
import org.meshtastic.core.resources.range_test_meta_antenna_model
import org.meshtastic.core.resources.range_test_meta_antenna_profile
import org.meshtastic.core.resources.range_test_meta_beacon_interval
import org.meshtastic.core.resources.range_test_meta_body_worn
import org.meshtastic.core.resources.range_test_meta_cable_loss
import org.meshtastic.core.resources.range_test_meta_environment
import org.meshtastic.core.resources.range_test_meta_environment_description
import org.meshtastic.core.resources.range_test_meta_frequency
import org.meshtastic.core.resources.range_test_meta_group_environment
import org.meshtastic.core.resources.range_test_meta_group_modem
import org.meshtastic.core.resources.range_test_meta_group_receiver
import org.meshtastic.core.resources.range_test_meta_group_transmitter
import org.meshtastic.core.resources.range_test_meta_hardware
import org.meshtastic.core.resources.range_test_meta_hop_limit
import org.meshtastic.core.resources.range_test_meta_indoor_outdoor
import org.meshtastic.core.resources.range_test_meta_mobility
import org.meshtastic.core.resources.range_test_meta_mounting
import org.meshtastic.core.resources.range_test_meta_node_id
import org.meshtastic.core.resources.range_test_meta_node_name
import org.meshtastic.core.resources.range_test_meta_pointing
import org.meshtastic.core.resources.range_test_meta_position
import org.meshtastic.core.resources.range_test_meta_preset
import org.meshtastic.core.resources.range_test_meta_region
import org.meshtastic.core.resources.range_test_meta_stationary
import org.meshtastic.core.resources.range_test_meta_tx_power
import org.meshtastic.core.resources.range_test_meta_typical_speed
import org.meshtastic.core.resources.range_test_meta_unknown_value
import org.meshtastic.core.resources.range_test_source_default
import org.meshtastic.core.resources.range_test_source_inferred
import org.meshtastic.core.resources.range_test_source_measured
import org.meshtastic.core.resources.range_test_source_unknown
import org.meshtastic.core.resources.range_test_source_user
import org.meshtastic.core.rfsim.model.EnvironmentType
import org.meshtastic.core.rfsim.model.ValueSource
import org.meshtastic.feature.rangetest.importer.MetadataGroup

internal fun groupLabel(group: MetadataGroup): StringResource = when (group) {
    MetadataGroup.TRANSMITTER -> Res.string.range_test_meta_group_transmitter
    MetadataGroup.RECEIVER -> Res.string.range_test_meta_group_receiver
    MetadataGroup.MODEM -> Res.string.range_test_meta_group_modem
    MetadataGroup.ENVIRONMENT -> Res.string.range_test_meta_group_environment
}

/** Label by the last path segment, so transmitter and receiver share one string per field (the card names the side). */
private val FIELD_LABELS: Map<String, StringResource> =
    mapOf(
        "nodeId" to Res.string.range_test_meta_node_id,
        "nodeName" to Res.string.range_test_meta_node_name,
        "position" to Res.string.range_test_meta_position,
        "altitudeM" to Res.string.range_test_meta_altitude,
        "hardwareModel" to Res.string.range_test_meta_hardware,
        "txPowerDbm" to Res.string.range_test_meta_tx_power,
        "cableLossDb" to Res.string.range_test_meta_cable_loss,
        "antennaGainDbi" to Res.string.range_test_meta_antenna_gain,
        "antennaModel" to Res.string.range_test_meta_antenna_model,
        "antennaHeightAglM" to Res.string.range_test_meta_antenna_height,
        "antennaProfileId" to Res.string.range_test_meta_antenna_profile,
        "antennaPointingTarget" to Res.string.range_test_meta_pointing,
        "mounting" to Res.string.range_test_meta_mounting,
        "bodyWorn" to Res.string.range_test_meta_body_worn,
        "stationary" to Res.string.range_test_meta_stationary,
        "mobilityType" to Res.string.range_test_meta_mobility,
        "typicalSpeedKmh" to Res.string.range_test_meta_typical_speed,
        "indoorOutdoor" to Res.string.range_test_meta_indoor_outdoor,
        "presetName" to Res.string.range_test_meta_preset,
        "frequencyMhz" to Res.string.range_test_meta_frequency,
        "region" to Res.string.range_test_meta_region,
        "hopLimit" to Res.string.range_test_meta_hop_limit,
        "beaconIntervalSec" to Res.string.range_test_meta_beacon_interval,
        "type" to Res.string.range_test_meta_environment,
        "description" to Res.string.range_test_meta_environment_description,
    )

internal fun fieldLabel(path: String): StringResource =
    FIELD_LABELS[path.substringAfterLast('.')] ?: Res.string.range_test_meta_unknown_value

internal fun sourceLabel(source: ValueSource): StringResource = when (source) {
    ValueSource.MEASURED -> Res.string.range_test_source_measured
    ValueSource.USER_PROVIDED -> Res.string.range_test_source_user
    ValueSource.INFERRED -> Res.string.range_test_source_inferred
    ValueSource.DEFAULT_ASSUMPTION -> Res.string.range_test_source_default
    ValueSource.UNKNOWN -> Res.string.range_test_source_unknown
}

internal fun environmentLabel(type: EnvironmentType): StringResource = when (type) {
    EnvironmentType.DENSE_URBAN -> Res.string.range_test_env_dense_urban
    EnvironmentType.URBAN -> Res.string.range_test_env_urban
    EnvironmentType.SUBURBAN -> Res.string.range_test_env_suburban
    EnvironmentType.RURAL -> Res.string.range_test_env_rural
    EnvironmentType.MOUNTAINOUS -> Res.string.range_test_env_mountainous
    EnvironmentType.COASTAL -> Res.string.range_test_env_coastal
    EnvironmentType.FOREST -> Res.string.range_test_env_forest
    EnvironmentType.UNKNOWN -> Res.string.range_test_meta_unknown_value
}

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
package org.meshtastic.feature.rangetest.importer

import org.meshtastic.core.rfsim.ingest.DeviceProfile
import org.meshtastic.core.rfsim.ingest.MeasurementSession
import org.meshtastic.core.rfsim.ingest.MetadataPaths
import org.meshtastic.core.rfsim.ingest.StationInfo

enum class MetadataFieldKind {
    TEXT,
    NUMBER,
    INTEGER,
    BOOLEAN,
    ENVIRONMENT,

    /** "latitude, longitude" in decimal degrees. */
    POSITION,
}

enum class MetadataGroup {
    TRANSMITTER,
    RECEIVER,
    MODEM,
    ENVIRONMENT,
}

/**
 * One editable metadata value, addressed by its provenance [path] (the key of `MeasurementSession.metadataProvenance`).
 * [read] renders the current value as text (null = unknown); [write] stores parsed text, null clearing it.
 */
class MetadataField(
    val path: String,
    val group: MetadataGroup,
    val kind: MetadataFieldKind,
    val read: (MeasurementSession) -> String?,
    val write: (MeasurementSession, Any?) -> MeasurementSession,
)

private enum class Station(val prefix: String, val group: MetadataGroup) {
    TX("transmitter", MetadataGroup.TRANSMITTER),
    RX("receiver", MetadataGroup.RECEIVER),
    ;

    fun of(s: MeasurementSession): StationInfo = if (this == TX) s.transmitter else s.receiver

    fun put(s: MeasurementSession, info: StationInfo): MeasurementSession =
        if (this == TX) s.copy(transmitter = info) else s.copy(receiver = info)
}

private fun station(
    st: Station,
    name: String,
    kind: MetadataFieldKind,
    get: (StationInfo) -> Any?,
    set: (StationInfo, Any?) -> StationInfo,
) = MetadataField(
    path = "${st.prefix}.$name",
    group = st.group,
    kind = kind,
    read = { s -> get(st.of(s))?.let(::render) },
    write = { s, v -> st.put(s, set(st.of(s), v)) },
)

private fun profile(
    st: Station,
    name: String,
    kind: MetadataFieldKind,
    get: (DeviceProfile) -> Any?,
    set: (DeviceProfile, Any?) -> DeviceProfile,
) = station(st, "profile.$name", kind, { it.profile?.let(get) }) { info, v ->
    info.copy(profile = set(info.profile ?: DeviceProfile(profileId = "${st.prefix}-profile"), v))
}

private fun render(value: Any): String = when (value) {
    is org.meshtastic.core.rfsim.geo.LatLon -> "${value.latitude}, ${value.longitude}"
    else -> value.toString()
}

private fun stationFields(st: Station): List<MetadataField> {
    val text = MetadataFieldKind.TEXT
    val num = MetadataFieldKind.NUMBER
    return listOf(
        station(st, "nodeId", text, { it.nodeId }) { i, v -> i.copy(nodeId = v as String?) },
        station(st, "nodeName", text, { it.nodeName }) { i, v -> i.copy(nodeName = v as String?) },
        station(st, "position", MetadataFieldKind.POSITION, { it.position }) { i, v ->
            i.copy(position = v as org.meshtastic.core.rfsim.geo.LatLon?)
        },
        station(st, "altitudeM", num, { it.altitudeM }) { i, v -> i.copy(altitudeM = v as Double?) },
        profile(st, "hardwareModel", text, { it.hardwareModel }) { p, v -> p.copy(hardwareModel = v as String?) },
        profile(st, "txPowerDbm", num, { it.txPowerDbm }) { p, v -> p.copy(txPowerDbm = v as Double?) },
        profile(st, "cableLossDb", num, { it.cableLossDb }) { p, v -> p.copy(cableLossDb = v as Double?) },
        profile(st, "antennaGainDbi", num, { it.antennaGainDbi }) { p, v -> p.copy(antennaGainDbi = v as Double?) },
        profile(st, "antennaModel", text, { it.antennaModel }) { p, v -> p.copy(antennaModel = v as String?) },
        profile(st, "antennaHeightAglM", num, { it.antennaHeightAglM }) { p, v ->
            p.copy(antennaHeightAglM = v as Double?)
        },
        station(st, "antennaProfileId", text, { it.antennaProfileId }) { i, v ->
            i.copy(antennaProfileId = v as String?)
        },
        station(st, "antennaPointingTarget", text, { it.antennaPointingTarget }) { i, v ->
            i.copy(antennaPointingTarget = v as String?)
        },
        station(st, "mounting", text, { it.mounting }) { i, v -> i.copy(mounting = v as String?) },
        station(st, "bodyWorn", MetadataFieldKind.BOOLEAN, { it.bodyWorn }) { i, v ->
            i.copy(bodyWorn = v as Boolean?)
        },
        station(st, "stationary", MetadataFieldKind.BOOLEAN, { it.stationary }) { i, v ->
            i.copy(stationary = v as Boolean?)
        },
        station(st, "mobilityType", text, { it.mobilityType }) { i, v -> i.copy(mobilityType = v as String?) },
        station(st, "typicalSpeedKmh", num, { it.typicalSpeedKmh }) { i, v ->
            i.copy(typicalSpeedKmh = v as Double?)
        },
        station(st, "indoorOutdoor", text, { it.indoorOutdoor }) { i, v -> i.copy(indoorOutdoor = v as String?) },
    )
        .filterNot { st == Station.RX && it.path.endsWith(".txPowerDbm") }
}

/** Every field of the import metadata form, in display order. */
object MetadataFields {
    /** User-stated speed: descriptive only, never used to invent timestamps. */
    const val TYPICAL_SPEED_SUFFIX = ".typicalSpeedKmh"

    private val TEXT = MetadataFieldKind.TEXT
    private val NUMBER = MetadataFieldKind.NUMBER
    private val INTEGER = MetadataFieldKind.INTEGER

    private const val ENV_DESCRIPTION = "environment.description"

    val all: List<MetadataField> = buildList {
        addAll(stationFields(Station.TX))
        addAll(stationFields(Station.RX))
        add(
            session(MetadataPaths.PRESET, MetadataGroup.MODEM, TEXT, { it.modem.presetName }) { s, v ->
                s.copy(modem = s.modem.copy(presetName = v as String?))
            },
        )
        add(
            session(MetadataPaths.FREQUENCY, MetadataGroup.MODEM, NUMBER, { it.modem.frequencyMhz }) { s, v ->
                s.copy(modem = s.modem.copy(frequencyMhz = v as Double?))
            },
        )
        add(
            session(MetadataPaths.REGION, MetadataGroup.MODEM, TEXT, { it.modem.region }) { s, v ->
                s.copy(modem = s.modem.copy(region = v as String?))
            },
        )
        add(
            session(MetadataPaths.HOP_LIMIT, MetadataGroup.MODEM, INTEGER, { it.modem.hopLimit }) { s, v ->
                s.copy(modem = s.modem.copy(hopLimit = v as Int?))
            },
        )
        add(
            session(MetadataPaths.BEACON_INTERVAL, MetadataGroup.MODEM, NUMBER, { it.beaconIntervalSec }) { s, v ->
                s.copy(beaconIntervalSec = v as Double?)
            },
        )
        add(EnvironmentField)
        add(
            session(ENV_DESCRIPTION, MetadataGroup.ENVIRONMENT, TEXT, { it.environment.description }) { s, v ->
                s.copy(environment = s.environment.copy(description = v as String?))
            },
        )
    }

    private fun session(
        path: String,
        group: MetadataGroup,
        kind: MetadataFieldKind,
        get: (MeasurementSession) -> Any?,
        set: (MeasurementSession, Any?) -> MeasurementSession,
    ) = MetadataField(path, group, kind, { s -> get(s)?.let(::render) }, set)

    fun byPath(path: String): MetadataField? = all.firstOrNull { it.path == path }
}

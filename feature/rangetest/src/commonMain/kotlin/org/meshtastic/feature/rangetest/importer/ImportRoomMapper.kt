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

import org.meshtastic.core.database.entity.RangeTestSampleEntity
import org.meshtastic.core.database.entity.RangeTestSessionEntity
import org.meshtastic.core.database.entity.RangeTestSessionRole
import org.meshtastic.core.rfsim.ingest.MeasurementSession
import org.meshtastic.core.rfsim.ingest.RFMeasurement
import org.meshtastic.core.rfsim.ingest.RowKind
import kotlin.math.roundToInt

/**
 * Maps a stored import onto the existing Room tables as a RECEIVER session, so the session list, the heatmap and the
 * CSV / KML export work unchanged. Native fields map 1:1; nothing is filled in.
 *
 * Time: `range_test_sample.time_millis` is a required column. CSV rows always carry their native time (the parser skips
 * rows without one). KML has no times, so its rows get their recording order (0, 1, 2, …) there — a sort key only,
 * never shown as a time: [ImportRecord.timestampsAvailable] is false for such sessions, the dashboard reads the untimed
 * rfsim measurements, and the CSV export leaves `time_millis` empty for them.
 */
internal object ImportRoomMapper {
    private const val NODE_ID_PREFIX = "!"
    private const val HEX = 16

    fun session(
        record: ImportRecord,
        session: MeasurementSession,
        measurements: List<RFMeasurement>,
    ): RangeTestSessionEntity {
        val tx = session.transmitter
        val times = measurements.mapNotNull { it.timestampMs }
        val start = if (record.timestampsAvailable) times.minOrNull() else null
        val end = if (record.timestampsAvailable) times.maxOrNull() else null
        return RangeTestSessionEntity(
            targetNodeNum = nodeNum(tx.nodeId),
            targetName = tx.nodeName ?: tx.nodeId ?: session.name ?: record.fileName,
            targetLatitude = tx.position?.latitude,
            targetLongitude = tx.position?.longitude,
            // Untimed (KML): the import time, labelled as such in the session list.
            startedAt = start ?: record.importedAtMs,
            endedAt = end ?: record.importedAtMs,
            role = RangeTestSessionRole.RECEIVER,
            importId = record.storeId,
        )
    }

    /** Room samples for every measurement with a native position; see [skipped] for the rest. */
    fun samples(roomSessionId: Long, measurements: List<RFMeasurement>, timed: Boolean): List<RangeTestSampleEntity> =
        measurements.filter(::storable).map { m ->
            val position = checkNotNull(m.receiverPosition)
            RangeTestSampleEntity(
                sessionId = roomSessionId,
                kind = m.kind.name,
                timeMillis = if (timed) checkNotNull(m.timestampMs) else m.recordIndex,
                latitude = position.latitude,
                longitude = position.longitude,
                accuracyM = m.gpsAccuracyM?.toFloat(),
                locationSource = m.locationSource.orEmpty(),
                seq = m.seq?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt(),
                rssi = m.rssiDbm?.roundToInt(),
                snr = m.snrDb?.toFloat(),
                hops = m.hops,
                distanceM = m.reportedDistanceM,
            )
        }

    fun skipped(measurements: List<RFMeasurement>): Int = measurements.count { !storable(it) }

    private fun storable(m: RFMeasurement): Boolean = m.receiverPosition != null && m.kind != RowKind.UNKNOWN

    private fun nodeNum(nodeId: String?): Int =
        nodeId?.removePrefix(NODE_ID_PREFIX)?.toLongOrNull(HEX)?.takeIf { it <= UInt.MAX_VALUE.toLong() }?.toInt() ?: 0
}

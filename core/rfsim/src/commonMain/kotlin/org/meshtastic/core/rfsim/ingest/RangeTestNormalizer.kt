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
import org.meshtastic.core.rfsim.geo.Wgs84

/**
 * [inferredMissedConfidence] is the observation confidence given to MISSED rows: the app declares them from timing and
 * sequence gaps, and a late arrival can still delete one, so they are less certain than a reception. It is a documented
 * default assumption, not a measured value.
 */
@Serializable
data class NormalizerConfig(
    val inferredMissedConfidence: Double = 0.7,
    val segmentation: SegmentationConfig = SegmentationConfig(),
)

/**
 * Native rows → [RFMeasurement]s, in time order (ties keep file order). Never fabricates: MISSED rows keep null
 * RSSI/SNR/hops; distances and bearings are only computed when the transmitter position is known.
 */
object RangeTestNormalizer {
    fun normalize(
        rows: List<MeshtasticRangeTestRow>,
        session: MeasurementSession?,
        config: NormalizerConfig = NormalizerConfig(),
    ): List<RFMeasurement> {
        val sorted = rows.sortedWith(compareBy({ it.timeMillis }, { it.recordIndex }))
        val assignments = SessionSegmenter.assign(sorted, config.segmentation)
        return sorted.mapIndexed { i, row -> toMeasurement(row, assignments[i], session, config) }
    }

    private fun toMeasurement(
        row: MeshtasticRangeTestRow,
        segment: SegmentAssignment,
        session: MeasurementSession?,
        config: NormalizerConfig,
    ): RFMeasurement {
        val rx = if (row.latitude != null && row.longitude != null) LatLon(row.latitude, row.longitude) else null
        val tx = session?.transmitter?.position
        val geodesic = if (rx != null && tx != null) Wgs84.inverse(tx, rx) else null
        val missed = row.kind == RowKind.MISSED
        val received = row.kind == RowKind.RECEIVED
        val txId = session?.transmitter?.nodeId
        val declared = session?.directLinkDeclaration
        val attribution = attribution(row, declared != null)
        val byDeclaration = attribution == LinkAttribution.DIRECT_CANDIDATE && row.hops == null
        val flags = buildSet {
            if (row.timeMillis == null) add(QcFlag.NO_TIMESTAMP)
            if (byDeclaration) add(QcFlag.DIRECT_BY_DECLARATION)
            if (segment.reset) add(QcFlag.SEQ_RESET)
            if (segment.wrapped) add(QcFlag.SEQ_WRAPAROUND)
            if (row.kind == RowKind.UNKNOWN) add(QcFlag.UNKNOWN_KIND)
        }
        return RFMeasurement(
            measurementId = "${session?.sessionId ?: "local"}:${row.recordIndex}",
            sessionId = session?.sessionId,
            segmentId = segment.segmentId,
            sourceLine = row.lineNumber,
            recordIndex = row.recordIndex,
            timestampMs = row.timeMillis,
            kind = row.kind,
            rawKind = row.rawKind,
            seq = row.seq,
            seqUnwrapped = segment.seqUnwrapped,
            receiverPosition = rx,
            gpsAccuracyM = row.accuracyM,
            locationSource = row.locationSource,
            rssiDbm = if (missed) null else row.rssiDbm,
            snrDb = if (missed) null else row.snrDb,
            hops = if (missed) null else row.hops,
            reportedDistanceM = row.distanceM,
            originalTxId = txId,
            lastHopTxId = if (attribution == LinkAttribution.DIRECT_CANDIDATE) txId else null,
            receiverId = session?.receiver?.nodeId,
            calculatedDistanceM = geodesic?.distanceM,
            bearingFromTxDeg = geodesic?.initialBearingDeg,
            packetReceived = if (row.kind.isPacketEvent) received else null,
            linkAttribution = attribution,
            observationConfidence = declared?.takeIf { byDeclaration }?.confidence ?: confidence(row.kind, config),
            timestampInferred = missed && row.timeMillis != null,
            positionInferred = missed,
            calibrationEligible =
            attribution == LinkAttribution.DIRECT_CANDIDATE && row.rssiDbm != null && tx != null && rx != null,
            qcFlags = flags,
            rawRow = row.rawRow,
        )
    }

    /**
     * DIRECT (hops 0) / RELAYED (hops > 0) / UNKNOWN (null hops, MISSED, unknown kind) / NOT_APPLICABLE (TRACK).
     * [declaredDirect] (a session [DirectLinkDeclaration]) turns null hops of a RECEIVED row into DIRECT.
     */
    fun attribution(row: MeshtasticRangeTestRow, declaredDirect: Boolean = false): LinkAttribution = when {
        row.kind == RowKind.TRACK -> LinkAttribution.NOT_APPLICABLE
        row.kind != RowKind.RECEIVED -> LinkAttribution.UNKNOWN
        row.hops == null -> if (declaredDirect) LinkAttribution.DIRECT_CANDIDATE else LinkAttribution.UNKNOWN
        row.hops == 0 -> LinkAttribution.DIRECT_CANDIDATE
        else -> LinkAttribution.RELAYED_CANDIDATE
    }

    private fun confidence(kind: RowKind, config: NormalizerConfig): Double = when (kind) {
        RowKind.RECEIVED,
        RowKind.TRACK,
        -> 1.0

        RowKind.MISSED -> config.inferredMissedConfidence

        RowKind.UNKNOWN -> 0.0
    }
}

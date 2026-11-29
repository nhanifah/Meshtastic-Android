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

/**
 * Which radio link an observation describes. With managed flooding a received packet may have come over a relay; its
 * RSSI/SNR then describe the last hop, not the transmitter→receiver link.
 */
@Serializable
enum class LinkAttribution {
    /** hops == 0: no relay was involved, so RSSI/SNR describe the transmitter→receiver link. */
    DIRECT_CANDIDATE,

    /** hops > 0: RSSI/SNR describe the last relay→receiver hop, whose transmitter is not in the CSV. */
    RELAYED_CANDIDATE,

    /** hops unknown (old firmware), and every MISSED beacon: a lost packet has no path. */
    UNKNOWN,

    /** TRACK rows: no packet at all. */
    NOT_APPLICABLE,
}

@Serializable
enum class Mobility {
    STATIONARY,
    MOVING,
    UNKNOWN,
}

/** Quality-control findings. Flags never delete a measurement; only [QcConfig.rejectFlags] mark it rejected. */
@Serializable
enum class QcFlag {
    POSITION_MISSING,
    GPS_ACCURACY_UNKNOWN,
    GPS_ACCURACY_POOR,
    GPS_ACCURACY_REJECT,
    LOCATION_SOURCE_PHONE,
    LOCATION_SOURCE_UNKNOWN,
    TIMESTAMP_INFERRED,
    POSITION_INFERRED,
    OUT_OF_ORDER_ROW,
    DUPLICATE_SEQ,
    SEQ_CONFLICT,
    SEQ_RESET,
    SEQ_WRAPAROUND,
    SEQ_REORDERED,
    SEQ_MISSING,
    UNREALISTIC_SPEED,
    INTERPOLATION_GAP_TOO_LARGE,
    NO_TRACK_BRACKET,
    DISTANCE_MISMATCH,
    POSSIBLE_SATURATION,
    RELAYED_LAST_HOP,
    HOPS_UNKNOWN,
    TX_POSITION_UNKNOWN,
    METADATA_INCOMPLETE,
    REPEATED_LOCATION,
    UNKNOWN_KIND,

    /** The source has no timestamp for this row: time-based checks, interpolation and speed are not available. */
    NO_TIMESTAMP,

    /** hops unknown, attributed to the direct link only because the session declares it (user-provided). */
    DIRECT_BY_DECLARATION,

    /**
     * Leading or trailing record of a session whose receiver started or ended at the transmitter's site (user
     * declaration, see [StationInfo.startsOrEndsAtTransmitterSite]): inside the TX building, its elevator, a stale GPS
     * fix. Kept for statistics, never a propagation or calibration sample.
     */
    AT_TRANSMITTER_SITE,
}

/**
 * A normalized range-test observation. Native fields are preserved unchanged; derived fields are computed on the WGS84
 * ellipsoid; inferred ones are marked. RSSI, SNR and hops are never invented: MISSED rows keep them null.
 *
 * QC fields ([qcFlags], [qcWeight], [qcRejected], [mobility], [interpolatedPosition], [speedMps]) are filled by
 * [MeasurementQc.run]; before that they hold their defaults and [calibrationEligible] ignores QC.
 */
@Serializable
data class RFMeasurement(
    val measurementId: String,
    val sessionId: String?,
    /** Run within the file (seq reset / long gap starts a new one), see [SessionSegmenter]. */
    val segmentId: Int,
    val sourceLine: Long,
    val recordIndex: Long,
    /** Null when the source carries no time (KML export); ordering then follows [recordIndex]. */
    val timestampMs: Long?,
    val kind: RowKind,
    val rawKind: String,
    val seq: Long?,
    /** [seq] with counter wraparound undone, comparable within a segment. */
    val seqUnwrapped: Long?,
    val receiverPosition: LatLon?,
    /** The native CSV has no altitude column: null unless supplied elsewhere. */
    val receiverAltitudeM: Double? = null,
    val gpsAccuracyM: Double?,
    val locationSource: String?,
    val rssiDbm: Double?,
    val snrDb: Double?,
    val hops: Int?,
    /** Native `distance_m`: haversine to the target's last node-DB position (not ground truth). */
    val reportedDistanceM: Double?,
    val originalTxId: String?,
    /** The node whose transmission was measured: the original sender when direct, unknown (null) when relayed. */
    val lastHopTxId: String?,
    val receiverId: String?,
    /** WGS84 (Vincenty) distance from the session's transmitter position to [receiverPosition]. */
    val calculatedDistanceM: Double?,
    /** Initial azimuth from the transmitter to the receiver, degrees from true north. */
    val bearingFromTxDeg: Double?,
    /** RECEIVED → true, MISSED → false, TRACK/unknown → null. */
    val packetReceived: Boolean?,
    val linkAttribution: LinkAttribution,
    /** 0–1: how much the observation itself is to be trusted (an inferred MISSED is lower than a reception). */
    val observationConfidence: Double,
    val timestampInferred: Boolean,
    val positionInferred: Boolean,
    /** RECEIVED ∧ direct candidate (hops 0, or declared) ∧ rssi known ∧ tx position known ∧ not QC-rejected. */
    val calibrationEligible: Boolean,
    val qcFlags: Set<QcFlag> = emptySet(),
    val qcWeight: Double = 1.0,
    val qcRejected: Boolean = false,
    val mobility: Mobility = Mobility.UNKNOWN,
    /** Receiver position at [timestampMs] interpolated between bracketing TRACK fixes (null when not possible). */
    val interpolatedPosition: LatLon? = null,
    val speedMps: Double? = null,
    val rawRow: Map<String, String?> = emptyMap(),
) {
    /** Best receiver position: the time-interpolated one for inferred positions, else the native one. */
    val bestPosition: LatLon?
        get() = if (positionInferred) interpolatedPosition ?: receiverPosition else receiverPosition

    /** Distance for binning: WGS84-calculated when possible, else the native reported one. */
    val bestDistanceM: Double?
        get() = calculatedDistanceM ?: reportedDistanceM
}

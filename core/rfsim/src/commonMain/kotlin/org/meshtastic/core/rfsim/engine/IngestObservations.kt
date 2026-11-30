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
package org.meshtastic.core.rfsim.engine

import org.meshtastic.core.rfsim.calib.SampleScope
import org.meshtastic.core.rfsim.ingest.LinkAttribution
import org.meshtastic.core.rfsim.ingest.MeasurementSession
import org.meshtastic.core.rfsim.ingest.QcFlag
import org.meshtastic.core.rfsim.ingest.RFMeasurement

/**
 * Adapter from normalized ingest data ([RFMeasurement] + [MeasurementSession]) to [Observation]s.
 *
 * * TRACK rows (no packet), rows without a position, rows rejected by QC and rows logged at the transmitter's site
 *   ([QcFlag.AT_TRANSMITTER_SITE]: not propagation samples) are dropped; the weight is QC weight × observation
 *   confidence.
 * * A RECEIVED row is DIRECT_LINK when it is a direct candidate (hops 0, or the session's user declaration that no
 *   relay was possible); its RSSI is used only then. Relayed or hop-unknown receptions are NETWORK and carry no RSSI.
 * * A MISSED row is a DIRECT_LINK label only under a direct-link declaration (with no relay, a loss can only be a loss
 *   of the direct link); otherwise it is a NETWORK label.
 * * Hand-aimed (pointing-test) sessions get weight 0 by default, see [classify]; every observation carries its
 *   [receiverGroup] so [CalibrationBridge] can refuse to pool RX-gain offsets of different receivers.
 * * Without timestamps (KML), the record index stands in for time so ordering is kept; temporal fold schemes are then
 *   meaningless and must not be used.
 */
object IngestObservations {
    /**
     * [role] defaults to [classify]: a POINTING_EXPERIMENT (receiver antenna aimed by hand) keeps its rows but with
     * weight 0, so it never enters the propagation/RSSI calibration; pass [SessionRole.PROPAGATION] explicitly only
     * together with a per-sample RX-gain uncertainty model of your own.
     */
    fun from(
        measurements: List<RFMeasurement>,
        session: MeasurementSession,
        role: SessionRole = classify(session),
    ): List<Observation> {
        val declared = session.directLinkDeclaration != null
        val group = receiverGroup(session)
        val keep = if (role == SessionRole.POINTING_EXPERIMENT) 0.0 else 1.0
        return measurements.mapNotNull { m ->
            val pos = m.bestPosition
            val label = m.packetReceived
            if (pos == null || label == null || m.qcRejected || QcFlag.AT_TRANSMITTER_SITE in m.qcFlags) {
                null
            } else {
                val direct = if (label) m.linkAttribution == LinkAttribution.DIRECT_CANDIDATE else declared
                Observation(
                    id = m.measurementId,
                    position = pos,
                    measuredRssiDbm = m.rssiDbm.takeIf { label && direct },
                    received = label,
                    scope = if (direct) SampleScope.DIRECT_LINK else SampleScope.NETWORK,
                    sessionId = m.sessionId ?: session.sessionId,
                    routeId = "${session.sessionId}#${m.segmentId}",
                    timestampMs = m.timestampMs ?: m.recordIndex,
                    weight = keep * (m.qcWeight * m.observationConfidence).coerceIn(0.0, 1.0),
                    receiverHeightAglM = session.receiver.profile?.antennaHeightAglM,
                    receiverGroup = group,
                    gpsAccuracyM = m.gpsAccuracyM,
                )
            }
        }
    }

    /**
     * A session whose receiver antenna was aimed by hand at a pointing target is a pointing experiment: its RX gain
     * varies per sample with an unknown aim error, so it is not a propagation calibration set. Detected from the
     * session's user metadata (`receiver.antennaPointingTarget` set and `receiver.mounting` mentioning "by hand").
     */
    fun classify(session: MeasurementSession): SessionRole {
        val r = session.receiver
        val byHand = r.mounting?.contains("by hand", ignoreCase = true) == true
        return if (r.antennaPointingTarget != null && byHand) {
            SessionRole.POINTING_EXPERIMENT
        } else {
            SessionRole.PROPAGATION
        }
    }

    /** RX hardware/antenna group: sessions of different groups must never share one constant-offset fit. */
    fun receiverGroup(session: MeasurementSession): String? {
        val p = session.receiver.profile
        return p?.profileId ?: p?.antennaModel
    }
}

/** What a measurement session can be used for. */
enum class SessionRole {
    PROPAGATION,

    /** Hand-aimed directional receiver: per-sample RX gain unknown; excluded from RSSI calibration by default. */
    POINTING_EXPERIMENT,
}

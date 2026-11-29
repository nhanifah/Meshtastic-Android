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

import kotlin.math.abs

/**
 * Per-measurement checks: position and GPS accuracy, location source, inferred timestamp/position, reported vs WGS84
 * distance, possible receiver saturation, relayed attribution, missing metadata.
 */
internal object QcSignalChecks {
    private const val RADIO = "RADIO"
    private const val PHONE = "PHONE"

    fun run(work: List<QcWork>, config: QcConfig, metadata: MetadataCompleteness) {
        work.forEach { w ->
            position(w, config)
            if (w.m.kind.isPacketEvent || w.m.kind == RowKind.UNKNOWN) packet(w, config, metadata)
        }
    }

    private fun position(w: QcWork, config: QcConfig) {
        val m = w.m
        if (m.receiverPosition == null) w.flags += QcFlag.POSITION_MISSING
        val accuracy = m.gpsAccuracyM
        when {
            accuracy == null -> w.flags += QcFlag.GPS_ACCURACY_UNKNOWN
            accuracy > config.gpsAccuracyRejectM -> w.flags += QcFlag.GPS_ACCURACY_REJECT
            accuracy > config.gpsAccuracyWarnM -> w.flags += QcFlag.GPS_ACCURACY_POOR
        }
        when (m.locationSource?.uppercase()) {
            PHONE -> w.flags += QcFlag.LOCATION_SOURCE_PHONE
            RADIO -> Unit
            else -> w.flags += QcFlag.LOCATION_SOURCE_UNKNOWN
        }
        if (m.timestampInferred) w.flags += QcFlag.TIMESTAMP_INFERRED
        if (m.positionInferred) w.flags += QcFlag.POSITION_INFERRED
    }

    private fun packet(w: QcWork, config: QcConfig, metadata: MetadataCompleteness) {
        val m = w.m
        val reported = m.reportedDistanceM
        val calculated = m.calculatedDistanceM
        if (reported != null && calculated != null) {
            val tolerance =
                config.distanceMismatchAbsM +
                    config.distanceMismatchAccuracyK * (m.gpsAccuracyM ?: 0.0) +
                    config.distanceMismatchRelative * calculated
            if (abs(reported - calculated) > tolerance) w.flags += QcFlag.DISTANCE_MISMATCH
        }
        val rssi = m.rssiDbm
        if (rssi != null && rssi >= config.saturationRssiDbm) w.flags += QcFlag.POSSIBLE_SATURATION
        if (m.kind == RowKind.RECEIVED) {
            val hops = m.hops
            when {
                hops == null -> w.flags += QcFlag.HOPS_UNKNOWN
                hops > 0 -> w.flags += QcFlag.RELAYED_LAST_HOP
            }
        }
        if (metadata.blocks(Analysis.CALCULATED_DISTANCE)) w.flags += QcFlag.TX_POSITION_UNKNOWN
        if (metadata.score < config.metadataIncompleteScore) w.flags += QcFlag.METADATA_INCOMPLETE
    }
}

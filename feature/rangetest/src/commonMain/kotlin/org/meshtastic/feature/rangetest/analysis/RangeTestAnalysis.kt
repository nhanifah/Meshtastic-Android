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
package org.meshtastic.feature.rangetest.analysis

import org.meshtastic.core.database.entity.RangeTestSampleEntity
import org.meshtastic.core.database.entity.RangeTestSessionEntity
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.ingest.MeasurementFilter
import org.meshtastic.core.rfsim.ingest.MeasurementQc
import org.meshtastic.core.rfsim.ingest.MeasurementSession
import org.meshtastic.core.rfsim.ingest.MeshtasticRangeTestRow
import org.meshtastic.core.rfsim.ingest.MetadataPaths
import org.meshtastic.core.rfsim.ingest.PdrCalculator
import org.meshtastic.core.rfsim.ingest.PdrReport
import org.meshtastic.core.rfsim.ingest.QcResult
import org.meshtastic.core.rfsim.ingest.RFMeasurement
import org.meshtastic.core.rfsim.ingest.RangeTestNormalizer
import org.meshtastic.core.rfsim.ingest.RowKind
import org.meshtastic.core.rfsim.ingest.SessionStatistics
import org.meshtastic.core.rfsim.model.ValueSource

/** PDR report and dashboard statistics of one (possibly filtered) set of measurements. */
data class AnalysisSummary(val pdr: PdrReport, val statistics: SessionStatistics)

/** Thin app-side composition of the `core:rfsim` ingest pipeline: normalize → QC → PDR → statistics. */
object RangeTestAnalysis {
    /** Origin label of a transmitter position taken from the recorded session's node-DB snapshot. */
    const val ORIGIN_NODE_DB = "node-db position at recording"
    private const val NODE_DB_POSITION_CONFIDENCE = 0.8

    fun qc(rows: List<MeshtasticRangeTestRow>, session: MeasurementSession): QcResult =
        MeasurementQc.run(RangeTestNormalizer.normalize(rows, session), session = session)

    fun summarize(
        measurements: List<RFMeasurement>,
        session: MeasurementSession?,
        filter: MeasurementFilter = MeasurementFilter(),
    ): AnalysisSummary {
        val sessions = listOfNotNull(session)
        val kept = filter.apply(measurements, sessions)
        val pdr = PdrCalculator.compute(kept, sessions = sessions)
        return AnalysisSummary(pdr, SessionStatistics.of(kept, pdr))
    }

    /**
     * A session recorded in the app, as rfsim rows: the Room samples map 1:1 onto the native CSV columns. The target
     * position the recorder captured from the node DB becomes the transmitter position, marked MEASURED with origin
     * [ORIGIN_NODE_DB] (the same rule the KML import applies to its target placemark).
     */
    fun recordedRows(samples: List<RangeTestSampleEntity>): List<MeshtasticRangeTestRow> =
        samples.mapIndexed { index, s ->
            MeshtasticRangeTestRow(
                lineNumber = index + 2L,
                recordIndex = index.toLong(),
                timeMillis = s.timeMillis,
                kind = RowKind.of(s.kind),
                rawKind = s.kind,
                seq = s.seq?.toLong(),
                latitude = s.latitude,
                longitude = s.longitude,
                accuracyM = s.accuracyM?.toDouble(),
                locationSource = s.locationSource.ifBlank { null },
                rssiDbm = s.rssi?.toDouble(),
                snrDb = s.snr?.toDouble(),
                hops = s.hops,
                distanceM = s.distanceM,
                rawRow = emptyMap(),
            )
        }

    fun recordedSession(entity: RangeTestSessionEntity): MeasurementSession {
        val lat = entity.targetLatitude
        val lon = entity.targetLongitude
        val base =
            MeasurementSession(
                sessionId = "recorded-${entity.id}",
                name = entity.targetName,
                transmitter =
                org.meshtastic.core.rfsim.ingest.StationInfo(
                    nodeName = entity.targetName,
                    position = if (lat != null && lon != null) LatLon(lat, lon) else null,
                ),
            )
        return if (base.transmitter.position != null) {
            base.withProvenance(
                MetadataPaths.TX_POSITION,
                ValueSource.MEASURED,
                NODE_DB_POSITION_CONFIDENCE,
                ORIGIN_NODE_DB,
            )
        } else {
            base
        }
    }
}

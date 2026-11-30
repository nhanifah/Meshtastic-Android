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

import org.meshtastic.core.database.entity.RangeTestSessionEntity
import org.meshtastic.core.rfsim.ingest.LinkAttribution
import org.meshtastic.core.rfsim.ingest.MeasurementFilter
import org.meshtastic.core.rfsim.ingest.MeasurementSession
import org.meshtastic.core.rfsim.ingest.MetadataCompleteness
import org.meshtastic.core.rfsim.ingest.QcFlag
import org.meshtastic.core.rfsim.ingest.RFMeasurement
import org.meshtastic.core.rfsim.ingest.RowKind
import org.meshtastic.core.rfsim.ingest.SessionMetadata
import org.meshtastic.feature.rangetest.importer.ImportRecord

/** A session's measurements and metadata as loaded for the dashboard. */
class DashboardSource(
    val entity: RangeTestSessionEntity,
    val record: ImportRecord?,
    val metadata: MeasurementSession,
    val measurements: List<RFMeasurement>,
)

/** A closed numeric range present in the data, used to bound the filter sliders. */
data class ValueRange(val min: Double, val max: Double) {
    companion object {
        fun of(values: List<Double>): ValueRange? =
            if (values.isEmpty()) null else ValueRange(values.min(), values.max())
    }
}

/** The ranges of the unfiltered session, so the filter controls never offer values that do not exist. */
data class FilterBounds(
    val distanceM: ValueRange? = null,
    val rssiDbm: ValueRange? = null,
    val snrDb: ValueRange? = null,
    val gpsAccuracyM: ValueRange? = null,
    val hops: List<Int> = emptyList(),
)

/** A data point in chart space: x and y in data units. */
data class ChartPoint(val x: Double, val y: Double)

/** One received beacon on the RSSI / SNR vs distance scatter plots. */
data class ScatterPoint(val distanceM: Double, val rssiDbm: Double?, val snrDb: Double?)

data class DashboardUiState(
    val loading: Boolean = true,
    val session: RangeTestSessionEntity? = null,
    /** The imported source file is gone (deleted, or another device's store); only the Room rows remain. */
    val sourceMissing: Boolean = false,
    val record: ImportRecord? = null,
    val metadata: MeasurementSession? = null,
    val completeness: MetadataCompleteness? = null,
    val filter: MeasurementFilter = MeasurementFilter(),
    val bounds: FilterBounds = FilterBounds(),
    val summary: AnalysisSummary? = null,
    val qcFlagCounts: Map<QcFlag, Int> = emptyMap(),
    val qcRejected: Int = 0,
    val attribution: Map<LinkAttribution, Int> = emptyMap(),
    val scatter: List<ScatterPoint> = emptyList(),
) {
    val timestampsAvailable: Boolean
        get() = summary?.statistics?.timestampsAvailable ?: (record?.timestampsAvailable ?: true)

    /** RSSI / SNR ranges exclude every MISSED beacon (it has no signal value), so PDR becomes meaningless. */
    val signalFilterActive: Boolean
        get() =
            filter.minRssiDbm != null || filter.maxRssiDbm != null || filter.minSnrDb != null || filter.maxSnrDb != null

    companion object {
        fun from(source: DashboardSource, filter: MeasurementFilter): DashboardUiState {
            val all = source.measurements
            val kept = filter.apply(all, listOf(source.metadata))
            val summary = RangeTestAnalysis.summarize(kept, source.metadata)
            val counts = HashMap<QcFlag, Int>()
            kept.forEach { m -> m.qcFlags.forEach { counts[it] = (counts[it] ?: 0) + 1 } }
            val packets = all.filter { it.kind.isPacketEvent }
            return DashboardUiState(
                loading = false,
                record = source.record,
                metadata = source.metadata,
                completeness = SessionMetadata.completeness(source.metadata),
                filter = filter,
                bounds =
                FilterBounds(
                    distanceM = ValueRange.of(packets.mapNotNull { it.bestDistanceM }),
                    rssiDbm = ValueRange.of(all.mapNotNull { it.rssiDbm }),
                    snrDb = ValueRange.of(all.mapNotNull { it.snrDb }),
                    gpsAccuracyM = ValueRange.of(all.mapNotNull { it.gpsAccuracyM }),
                    hops = all.mapNotNull { it.hops }.distinct().sorted(),
                ),
                summary = summary,
                qcFlagCounts = counts,
                qcRejected = kept.count { it.qcRejected },
                attribution = kept.filter { it.kind == RowKind.RECEIVED }.groupingBy { it.linkAttribution }.eachCount(),
                scatter =
                kept
                    .filter { it.kind == RowKind.RECEIVED }
                    .mapNotNull { m -> m.bestDistanceM?.let { ScatterPoint(it, m.rssiDbm, m.snrDb) } },
            )
        }
    }
}

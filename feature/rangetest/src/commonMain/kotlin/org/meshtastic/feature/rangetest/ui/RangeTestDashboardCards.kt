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

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.common.util.MeasurementSystem
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.range_test_attr_direct
import org.meshtastic.core.resources.range_test_attr_relayed
import org.meshtastic.core.resources.range_test_attr_unknown
import org.meshtastic.core.resources.range_test_chart_pdr_distance
import org.meshtastic.core.resources.range_test_chart_rssi_distance
import org.meshtastic.core.resources.range_test_chart_snr_distance
import org.meshtastic.core.resources.range_test_charts
import org.meshtastic.core.resources.range_test_counts
import org.meshtastic.core.resources.range_test_counts_conflicts
import org.meshtastic.core.resources.range_test_counts_duplicates
import org.meshtastic.core.resources.range_test_counts_segments
import org.meshtastic.core.resources.range_test_counts_total
import org.meshtastic.core.resources.range_test_counts_unique
import org.meshtastic.core.resources.range_test_dist_calculated
import org.meshtastic.core.resources.range_test_dist_reported
import org.meshtastic.core.resources.range_test_gps_accuracy
import org.meshtastic.core.resources.range_test_gps_missing
import org.meshtastic.core.resources.range_test_import_private
import org.meshtastic.core.resources.range_test_import_untimed
import org.meshtastic.core.resources.range_test_imported_from
import org.meshtastic.core.resources.range_test_recorded_in_app
import org.meshtastic.core.resources.range_test_route_distance
import org.meshtastic.core.resources.range_test_signal
import org.meshtastic.core.resources.range_test_source
import org.meshtastic.core.resources.range_test_speed
import org.meshtastic.core.resources.range_test_summary_duration
import org.meshtastic.core.resources.range_test_time_and_route
import org.meshtastic.core.resources.rssi
import org.meshtastic.core.resources.snr
import org.meshtastic.core.rfsim.ingest.LinkAttribution
import org.meshtastic.core.rfsim.ingest.RowKind
import org.meshtastic.core.rfsim.ingest.SessionStatistics
import org.meshtastic.feature.rangetest.analysis.ChartPoint
import org.meshtastic.feature.rangetest.analysis.DashboardUiState
import org.meshtastic.feature.rangetest.analysis.ScatterPoint

private const val SECONDS_PER_MINUTE = 60.0

@Composable
internal fun SourceCard(state: DashboardUiState, modifier: Modifier = Modifier) {
    SectionCard(stringResource(Res.string.range_test_source), modifier) {
        val record = state.record
        if (record == null) {
            Text(stringResource(Res.string.range_test_recorded_in_app))
        } else {
            Text(stringResource(Res.string.range_test_imported_from, record.fileName, record.format.name))
            MutedText("SHA-256 ${record.sha256.take(SHA_PREFIX)}…")
            MutedText(stringResource(Res.string.range_test_import_private))
            if (!record.timestampsAvailable) {
                Text(
                    stringResource(Res.string.range_test_import_untimed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
        }
        state.metadata?.name?.let { MutedText(it) }
    }
}

private const val SHA_PREFIX = 16

@Composable
internal fun CountsCard(
    stats: SessionStatistics,
    attribution: Map<LinkAttribution, Int>,
    modifier: Modifier = Modifier,
) {
    SectionCard(stringResource(Res.string.range_test_counts), modifier) {
        KeyValue(stringResource(Res.string.range_test_counts_total), stats.totalRows.toString())
        listOf(RowKind.RECEIVED, RowKind.MISSED, RowKind.TRACK).forEach { kind ->
            KeyValue(stringResource(kindLabel(kind)), (stats.kindCounts[kind] ?: 0).toString())
        }
        KeyValue(stringResource(Res.string.range_test_counts_unique), stats.uniqueSeqs.toString())
        KeyValue(stringResource(Res.string.range_test_counts_duplicates), stats.duplicateRows.toString())
        KeyValue(stringResource(Res.string.range_test_counts_conflicts), stats.conflicts.toString())
        KeyValue(stringResource(Res.string.range_test_counts_segments), stats.segmentCount.toString())
        KeyValue(
            stringResource(Res.string.range_test_attr_direct),
            (attribution[LinkAttribution.DIRECT_CANDIDATE] ?: 0).toString(),
        )
        KeyValue(
            stringResource(Res.string.range_test_attr_relayed),
            (attribution[LinkAttribution.RELAYED_CANDIDATE] ?: 0).toString(),
        )
        KeyValue(
            stringResource(Res.string.range_test_attr_unknown),
            (attribution[LinkAttribution.UNKNOWN] ?: 0).toString(),
        )
    }
}

@Composable
internal fun SignalCard(stats: SessionStatistics, units: MeasurementSystem, modifier: Modifier = Modifier) {
    SectionCard(stringResource(Res.string.range_test_signal), modifier) {
        KeyValue(stringResource(Res.string.rssi), orNotAvailable(minMedianMax(stats.rssiDbm, "dBm", 1)))
        KeyValue(stringResource(Res.string.snr), orNotAvailable(minMedianMax(stats.snrDb, "dB", 1)))
        KeyValue(stringResource(Res.string.range_test_dist_reported), distanceRange(stats.reportedDistanceM, units))
        KeyValue(stringResource(Res.string.range_test_dist_calculated), distanceRange(stats.calculatedDistanceM, units))
        val acc = stats.gpsAccuracyM
        KeyValue(
            stringResource(Res.string.range_test_gps_accuracy),
            orNotAvailable(
                acc?.let {
                    listOf(it.p05, it.p25, it.median, it.p75, it.p95).joinToString(" / ") { v ->
                        number(v, 1).orEmpty()
                    } + " m"
                },
            ),
        )
        KeyValue(stringResource(Res.string.range_test_gps_missing), stats.gpsAccuracyMissing.toString())
    }
}

@Composable
private fun distanceRange(stats: org.meshtastic.core.rfsim.ingest.SummaryStats?, units: MeasurementSystem): String =
    orNotAvailable(stats?.let { "${formatDistance(it.min, units)} – ${formatDistance(it.max, units)}" })

/** Duration and speeds need timestamps: for untimed (KML) sessions they read "not available", never an estimate. */
@Composable
internal fun TimeCard(stats: SessionStatistics, units: MeasurementSystem, modifier: Modifier = Modifier) {
    SectionCard(stringResource(Res.string.range_test_time_and_route), modifier) {
        KeyValue(
            stringResource(Res.string.range_test_summary_duration),
            orNotAvailable(stats.durationS?.let { "${number(it / SECONDS_PER_MINUTE, 1)} min" }),
        )
        KeyValue(stringResource(Res.string.range_test_route_distance), formatDistance(stats.routeDistanceM, units))
        KeyValue(
            stringResource(Res.string.range_test_speed),
            orNotAvailable(stats.speedMps?.let { "${number(it.median, 1)} / ${number(it.p95, 1)} m/s" }),
        )
    }
}

@Composable
internal fun ChartsCard(
    stats: SessionStatistics,
    scatter: List<ScatterPoint>,
    units: MeasurementSystem,
    modifier: Modifier = Modifier,
) {
    val series = stats.distanceSeries
    val xLabels =
        if (series.isEmpty()) {
            "" to ""
        } else {
            formatDistance(series.first().lowerM, units) to formatDistance(series.last().upperM, units)
        }
    SectionCard(stringResource(Res.string.range_test_charts), modifier) {
        Text(stringResource(Res.string.range_test_chart_pdr_distance), style = MaterialTheme.typography.titleSmall)
        PdrDistanceChart(
            series = series,
            xLabels = xLabels,
            description =
            series.joinToString("; ") { p ->
                "${formatDistance(p.lowerM, units)}–${formatDistance(p.upperM, units)}: " +
                    "${percent(p.pdr, 0).orEmpty()} (${p.received}/${p.packetEvents})"
            },
        )
        ScatterSection(
            Res.string.range_test_chart_rssi_distance,
            scatter.mapNotNull { s -> s.rssiDbm?.let { ChartPoint(s.distanceM, it) } },
            "dBm",
            xLabels,
        )
        ScatterSection(
            Res.string.range_test_chart_snr_distance,
            scatter.mapNotNull { s -> s.snrDb?.let { ChartPoint(s.distanceM, it) } },
            "dB",
            xLabels,
        )
    }
}

@Composable
private fun ScatterSection(
    title: org.jetbrains.compose.resources.StringResource,
    points: List<ChartPoint>,
    unit: String,
    xLabels: Pair<String, String>,
) {
    Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
    val yMax = points.maxOfOrNull { it.y }
    val yMin = points.minOfOrNull { it.y }
    val label = stringResource(title)
    ScatterChart(
        points = points,
        xLabels = xLabels,
        yLabels = "${number(yMax, 0).orEmpty()} $unit" to "${number(yMin, 0).orEmpty()} $unit",
        description = "$label: ${points.size}, ${number(yMin, 1).orEmpty()} – ${number(yMax, 1).orEmpty()} $unit",
    )
}

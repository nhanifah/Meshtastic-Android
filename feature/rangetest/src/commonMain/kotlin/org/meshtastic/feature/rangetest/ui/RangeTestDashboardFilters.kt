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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.range_test_filter_accuracy
import org.meshtastic.core.resources.range_test_filter_distance
import org.meshtastic.core.resources.range_test_filter_eligible
import org.meshtastic.core.resources.range_test_filter_exclude_rejected
import org.meshtastic.core.resources.range_test_filter_hops
import org.meshtastic.core.resources.range_test_filter_reset
import org.meshtastic.core.resources.range_test_filter_rssi
import org.meshtastic.core.resources.range_test_filter_signal_warning
import org.meshtastic.core.resources.range_test_filter_snr
import org.meshtastic.core.resources.range_test_filters
import org.meshtastic.core.rfsim.ingest.MeasurementFilter
import org.meshtastic.core.rfsim.ingest.RowKind
import org.meshtastic.feature.rangetest.analysis.FilterBounds
import org.meshtastic.feature.rangetest.analysis.ValueRange

/**
 * Dashboard filters, each a [MeasurementFilter] criterion (null = no constraint). Ranges are bounded by the values that
 * exist in the session; dragging a range back to its full extent clears it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DashboardFilters(
    filter: MeasurementFilter,
    bounds: FilterBounds,
    signalWarning: Boolean,
    onChange: (MeasurementFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    SectionCard(stringResource(Res.string.range_test_filters), modifier) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SHOWN_KINDS.forEach { kind ->
                val selected = filter.kinds?.contains(kind) != false
                FilterChip(
                    selected = selected,
                    onClick = { onChange(filter.copy(kinds = toggle(filter.kinds, kind, SHOWN_KINDS))) },
                    label = { Text(stringResource(kindLabel(kind))) },
                )
            }
        }
        if (bounds.hops.isNotEmpty()) HopsFilter(filter, bounds.hops, onChange)
        bounds.distanceM?.let { range ->
            RangeFilter(
                stringResource(Res.string.range_test_filter_distance),
                range,
                filter.minDistanceM,
                filter.maxDistanceM,
            ) { lo, hi ->
                onChange(filter.copy(minDistanceM = lo, maxDistanceM = hi))
            }
        }
        bounds.rssiDbm?.let { range ->
            RangeFilter(
                stringResource(Res.string.range_test_filter_rssi),
                range,
                filter.minRssiDbm,
                filter.maxRssiDbm,
            ) { lo, hi ->
                onChange(filter.copy(minRssiDbm = lo, maxRssiDbm = hi))
            }
        }
        bounds.snrDb?.let { range ->
            RangeFilter(stringResource(Res.string.range_test_filter_snr), range, filter.minSnrDb, filter.maxSnrDb) {
                    lo,
                    hi,
                ->
                onChange(filter.copy(minSnrDb = lo, maxSnrDb = hi))
            }
        }
        if (signalWarning) {
            Text(
                stringResource(Res.string.range_test_filter_signal_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        bounds.gpsAccuracyM?.let { range -> AccuracyFilter(range, filter, onChange) }
        SwitchRow(stringResource(Res.string.range_test_filter_eligible), filter.calibrationEligibleOnly) {
            onChange(filter.copy(calibrationEligibleOnly = it))
        }
        SwitchRow(stringResource(Res.string.range_test_filter_exclude_rejected), filter.excludeRejected) {
            onChange(filter.copy(excludeRejected = it))
        }
        TextButton(onClick = { onChange(MeasurementFilter()) }) {
            Text(stringResource(Res.string.range_test_filter_reset))
        }
    }
}

private val SHOWN_KINDS = setOf(RowKind.RECEIVED, RowKind.MISSED, RowKind.TRACK)

/** Toggles [value] in a nullable "all" set: null means everything selected; selecting everything again returns null. */
private fun <T> toggle(current: Set<T>?, value: T, all: Set<T>): Set<T>? {
    val base = current ?: all
    val next = if (value in base) base - value else base + value
    return if (next.containsAll(all)) null else next
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HopsFilter(filter: MeasurementFilter, hops: List<Int>, onChange: (MeasurementFilter) -> Unit) = Column {
    Text(stringResource(Res.string.range_test_filter_hops), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        hops.forEach { hop ->
            FilterChip(
                selected = filter.hops?.contains(hop) != false,
                onClick = { onChange(filter.copy(hops = toggle(filter.hops, hop, hops.toSet()))) },
                label = { Text(hop.toString()) },
            )
        }
    }
}

@Composable
private fun RangeFilter(
    label: String,
    range: ValueRange,
    min: Double?,
    max: Double?,
    onChange: (Double?, Double?) -> Unit,
) = Column {
    val lo = (min ?: range.min).toFloat()
    val hi = (max ?: range.max).toFloat()
    Text(
        "$label: ${number(lo.toDouble(), 1)} – ${number(hi.toDouble(), 1)}",
        style = MaterialTheme.typography.labelLarge,
    )
    if (range.max > range.min) {
        RangeSlider(
            value = lo..hi,
            onValueChange = { r ->
                val newLo = r.start.toDouble().takeIf { it > range.min }
                val newHi = r.endInclusive.toDouble().takeIf { it < range.max }
                onChange(newLo, newHi)
            },
            valueRange = range.min.toFloat()..range.max.toFloat(),
        )
    }
}

@Composable
private fun AccuracyFilter(range: ValueRange, filter: MeasurementFilter, onChange: (MeasurementFilter) -> Unit) =
    Column {
        val value = (filter.maxGpsAccuracyM ?: range.max).toFloat()
        Text(
            "${stringResource(Res.string.range_test_filter_accuracy)}: ≤ ${number(value.toDouble(), 0)} m",
            style = MaterialTheme.typography.labelLarge,
        )
        if (range.max > range.min) {
            Slider(
                value = value,
                onValueChange = { v ->
                    onChange(filter.copy(maxGpsAccuracyM = v.toDouble().takeIf { it < range.max }))
                },
                valueRange = range.min.toFloat()..range.max.toFloat(),
            )
        }
    }

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

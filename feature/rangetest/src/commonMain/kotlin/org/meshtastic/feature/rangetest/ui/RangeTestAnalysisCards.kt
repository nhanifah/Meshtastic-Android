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
import org.meshtastic.core.resources.range_test_direct_link_pdr
import org.meshtastic.core.resources.range_test_direct_link_pdr_unavailable
import org.meshtastic.core.resources.range_test_kind_missed
import org.meshtastic.core.resources.range_test_kind_received
import org.meshtastic.core.resources.range_test_kind_track
import org.meshtastic.core.resources.range_test_kind_unknown
import org.meshtastic.core.resources.range_test_metadata_gaps
import org.meshtastic.core.resources.range_test_metadata_gaps_none
import org.meshtastic.core.resources.range_test_neff_interval
import org.meshtastic.core.resources.range_test_observed_pdr
import org.meshtastic.core.resources.range_test_observed_pdr_note
import org.meshtastic.core.resources.range_test_qc_flags
import org.meshtastic.core.resources.range_test_qc_none
import org.meshtastic.core.resources.range_test_qc_rejected
import org.meshtastic.core.resources.range_test_wilson_interval
import org.meshtastic.core.rfsim.ingest.MetadataCompleteness
import org.meshtastic.core.rfsim.ingest.PdrReport
import org.meshtastic.core.rfsim.ingest.QcFlag
import org.meshtastic.core.rfsim.ingest.RowKind

/** Enum identifiers as readable words ("GPS_ACCURACY_POOR" → "gps accuracy poor"); QC codes are technical labels. */
internal fun humanize(name: String): String = name.lowercase().replace('_', ' ')

internal fun kindLabel(kind: RowKind) = when (kind) {
    RowKind.RECEIVED -> Res.string.range_test_kind_received
    RowKind.MISSED -> Res.string.range_test_kind_missed
    RowKind.TRACK -> Res.string.range_test_kind_track
    RowKind.UNKNOWN -> Res.string.range_test_kind_unknown
}

/**
 * Observed end-to-end PDR (network level: a beacon counts as delivered whether it came directly or over relays) with
 * the Wilson 95 % interval and the interval from the autocorrelation-corrected effective sample size. A direct-link PDR
 * is shown only when the rfsim report says it is identifiable.
 */
@Composable
internal fun PdrCard(report: PdrReport, modifier: Modifier = Modifier) {
    val overall = report.overall
    SectionCard(stringResource(Res.string.range_test_observed_pdr), modifier) {
        Text(orNotAvailable(pdrValue(overall)), style = MaterialTheme.typography.headlineSmall)
        KeyValue(
            stringResource(Res.string.range_test_wilson_interval),
            orNotAvailable(interval(overall.wilsonLow, overall.wilsonHigh)),
        )
        KeyValue(
            stringResource(Res.string.range_test_neff_interval, number(overall.effectiveSampleSize, 1).orEmpty()),
            orNotAvailable(interval(overall.effectiveLow, overall.effectiveHigh)),
        )
        Text(
            stringResource(Res.string.range_test_observed_pdr_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val direct = report.directLink
        val estimate = direct.estimate
        if (direct.identifiable && estimate != null) {
            KeyValue(stringResource(Res.string.range_test_direct_link_pdr), orNotAvailable(pdrValue(estimate)))
            Text(direct.reason, style = MaterialTheme.typography.bodySmall)
        } else {
            Text(
                stringResource(Res.string.range_test_direct_link_pdr_unavailable, direct.reason),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun MetadataGapsCard(completeness: MetadataCompleteness, modifier: Modifier = Modifier) {
    SectionCard(stringResource(Res.string.range_test_metadata_gaps), modifier) {
        if (completeness.gaps.isEmpty()) Text(stringResource(Res.string.range_test_metadata_gaps_none))
        completeness.gaps.forEach { gap ->
            Text(
                "${stringResource(fieldLabel(gap.path))} (${gap.path}): " +
                    gap.blocks.joinToString { humanize(it.name) },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
internal fun QcFlagsCard(counts: Map<QcFlag, Int>, rejected: Int, modifier: Modifier = Modifier) {
    SectionCard(stringResource(Res.string.range_test_qc_flags), modifier) {
        KeyValue(stringResource(Res.string.range_test_qc_rejected), rejected.toString())
        if (counts.isEmpty()) Text(stringResource(Res.string.range_test_qc_none))
        counts.entries
            .sortedByDescending { it.value }
            .forEach { (flag, n) -> KeyValue(humanize(flag.name), n.toString()) }
    }
}

/** Distances in the user's units with the given label: "1.2 km". */
@Composable
internal fun distanceText(meters: Double?, units: MeasurementSystem): String =
    orNotAvailable(meters?.let { formatDistance(it, units) })

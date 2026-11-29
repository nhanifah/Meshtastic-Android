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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.common.util.NumberFormatter
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.range_test_not_available
import org.meshtastic.core.rfsim.ingest.PdrEstimate
import org.meshtastic.core.rfsim.ingest.SummaryStats

private const val PERCENT = 100.0

internal fun percent(fraction: Double?, decimals: Int = 1): String? = fraction?.let {
    "${NumberFormatter.format(it * PERCENT, decimals)}%"
}

internal fun number(value: Double?, decimals: Int = 1): String? = value?.let { NumberFormatter.format(it, decimals) }

/** "87.5% (35/40)". */
internal fun pdrValue(estimate: PdrEstimate): String? =
    percent(estimate.pdr)?.let { "$it (${estimate.received}/${estimate.total})" }

/** "80.1–92.3%" or null when the interval is undefined (no outcomes). */
internal fun interval(low: Double?, high: Double?): String? = if (low != null && high != null) {
    "${NumberFormatter.format(low * PERCENT, 1)}–${NumberFormatter.format(high * PERCENT, 1)}%"
} else {
    null
}

/** "min −120 · median −104 · max −62" in the given unit. */
internal fun minMedianMax(stats: SummaryStats?, unit: String, decimals: Int = 1): String? = stats?.let {
    listOf(it.min, it.median, it.max).joinToString(" / ") { v -> NumberFormatter.format(v, decimals) } + " $unit"
}

@Composable
internal fun orNotAvailable(text: String?): String = text ?: stringResource(Res.string.range_test_not_available)

/** A titled card section, its title marked as a heading for screen readers. */
@Composable
internal fun SectionCard(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            content()
        }
    }
}

/** One "label: value" line; value right-aligned so columns of numbers line up. */
@Composable
internal fun KeyValue(label: String, value: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

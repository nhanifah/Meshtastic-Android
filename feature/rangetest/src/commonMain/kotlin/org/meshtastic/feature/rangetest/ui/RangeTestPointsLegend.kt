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
@file:Suppress("MagicNumber")

package org.meshtastic.feature.rangetest.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.range_test_point_direct
import org.meshtastic.core.resources.range_test_point_missed
import org.meshtastic.core.resources.range_test_point_relayed
import org.meshtastic.core.resources.range_test_point_unknown_hops
import org.meshtastic.core.resources.range_test_points_legend_colors
import org.meshtastic.core.resources.range_test_view_heatmap
import org.meshtastic.core.resources.range_test_view_points
import org.meshtastic.core.resources.range_test_view_prediction
import org.meshtastic.core.ui.util.RangeTestPointClass
import org.meshtastic.feature.rangetest.RangeTestMapView
import org.meshtastic.feature.rangetest.RangeTestPoints
import org.meshtastic.feature.rangetest.SignalBand

private val SYMBOL_SIZE = 16.dp
private val RELAYED_RING = Color(0xFF212121)

internal fun pointClassLabel(pointClass: RangeTestPointClass): StringResource = when (pointClass) {
    RangeTestPointClass.DIRECT -> Res.string.range_test_point_direct
    RangeTestPointClass.RELAYED -> Res.string.range_test_point_relayed
    RangeTestPointClass.UNKNOWN_HOPS -> Res.string.range_test_point_unknown_hops
    RangeTestPointClass.MISSED -> Res.string.range_test_point_missed
}

@Composable
internal fun MapViewSelector(view: RangeTestMapView, onView: (RangeTestMapView) -> Unit) {
    val views =
        listOf(
            RangeTestMapView.HEATMAP to Res.string.range_test_view_heatmap,
            RangeTestMapView.POINTS to Res.string.range_test_view_points,
            RangeTestMapView.PREDICTION to Res.string.range_test_view_prediction,
        )
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        views.forEachIndexed { index, (v, label) ->
            SegmentedButton(
                selected = view == v,
                onClick = { onView(v) },
                shape = SegmentedButtonDefaults.itemShape(index, views.size),
            ) {
                Text(stringResource(label))
            }
        }
    }
}

/**
 * The points-view legend, which doubles as the show/hide toggle per class: each chip carries the class symbol (the same
 * one the map draws), its name and its count.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PointsLegend(
    counts: Map<RangeTestPointClass, Int>,
    hidden: Set<RangeTestPointClass>,
    onToggle: (RangeTestPointClass) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RangeTestPointClass.entries.forEach { pointClass ->
                FilterChip(
                    selected = pointClass !in hidden,
                    onClick = { onToggle(pointClass) },
                    leadingIcon = { PointSymbol(pointClass) },
                    label = { Text("${stringResource(pointClassLabel(pointClass))} (${counts[pointClass] ?: 0})") },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            SignalBand.entries
                .filter { it != SignalBand.MISSED }
                .forEach { band ->
                    Canvas(Modifier.size(12.dp)) { drawCircle(Color(band.argb)) }
                }
            Text(
                stringResource(Res.string.range_test_points_legend_colors),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

/** Draws the map symbol of [pointClass] (filled / ringed dot, hollow loss ring) in a neutral reception colour. */
@Composable
private fun PointSymbol(pointClass: RangeTestPointClass) {
    val fill = Color(SignalBand.GOOD.argb)
    val missed = Color(RangeTestPoints.MISSED_ARGB)
    Canvas(Modifier.size(SYMBOL_SIZE)) {
        val r = size.minDimension / 2
        when (pointClass) {
            RangeTestPointClass.DIRECT -> {
                drawCircle(fill, r * 0.8f)
                drawCircle(Color.White, r * 0.8f, style = Stroke(width = r * 0.15f))
            }

            RangeTestPointClass.RELAYED -> {
                drawCircle(fill, r * 0.6f)
                drawCircle(RELAYED_RING, r * 0.8f, style = Stroke(width = r * 0.4f))
            }

            RangeTestPointClass.UNKNOWN_HOPS -> {
                drawCircle(RELAYED_RING.copy(alpha = 0.3f), r)
                drawCircle(fill, r * 0.6f)
                drawCircle(Color.White, r * 0.8f, style = Stroke(width = r * 0.4f))
            }

            RangeTestPointClass.MISSED -> drawCircle(missed, r * 0.75f, style = Stroke(width = r * 0.35f))
        }
    }
}

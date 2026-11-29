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

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.meshtastic.core.rfsim.ingest.DistanceSeriesPoint
import org.meshtastic.feature.rangetest.analysis.ChartPoint

private val CHART_HEIGHT = 160.dp
private const val POINT_RADIUS_PX = 4f
private const val BAR_GAP_FRACTION = 0.15f
private const val AXIS_STROKE_PX = 2f

/**
 * Bars of the received fraction per distance band (0–100 %). [description] is read by screen readers instead of the
 * drawing, so it must carry the data (e.g. "0–250 m: 92 %, …").
 */
@Composable
internal fun PdrDistanceChart(
    series: List<DistanceSeriesPoint>,
    xLabels: Pair<String, String>,
    description: String,
    modifier: Modifier = Modifier,
) {
    val bar = MaterialTheme.colorScheme.primary
    val axis = MaterialTheme.colorScheme.onSurfaceVariant
    ChartFrame(yLabels = "100%" to "0%", xLabels = xLabels, description = description, modifier = modifier) {
        drawAxes(axis)
        if (series.isEmpty()) return@ChartFrame
        val first = series.first().lowerM
        val span = (series.last().upperM - first).coerceAtLeast(1.0)
        series.forEach { p ->
            val pdr = p.pdr ?: return@forEach
            val left = ((p.lowerM - first) / span * size.width).toFloat()
            val width = ((p.upperM - p.lowerM) / span * size.width).toFloat()
            val gap = width * BAR_GAP_FRACTION / 2
            val top = (size.height * (1 - pdr)).toFloat()
            drawRect(bar, Offset(left + gap, top), Size(width - 2 * gap, size.height - top))
        }
    }
}

/** Scatter of [points]; the y range is taken from the data so the cloud fills the frame. */
@Composable
internal fun ScatterChart(
    points: List<ChartPoint>,
    xLabels: Pair<String, String>,
    yLabels: Pair<String, String>,
    description: String,
    modifier: Modifier = Modifier,
) {
    val dot = MaterialTheme.colorScheme.primary
    val axis = MaterialTheme.colorScheme.onSurfaceVariant
    ChartFrame(yLabels = yLabels, xLabels = xLabels, description = description, modifier = modifier) {
        drawAxes(axis)
        if (points.isEmpty()) return@ChartFrame
        val xMin = points.minOf { it.x }
        val xSpan = (points.maxOf { it.x } - xMin).coerceAtLeast(1.0)
        val yMin = points.minOf { it.y }
        val ySpan = (points.maxOf { it.y } - yMin).coerceAtLeast(1.0)
        points.forEach { p ->
            val x = ((p.x - xMin) / xSpan * size.width).toFloat()
            val y = (size.height - (p.y - yMin) / ySpan * size.height).toFloat()
            drawCircle(dot.copy(alpha = 0.6f), POINT_RADIUS_PX, Offset(x, y))
        }
    }
}

private fun DrawScope.drawAxes(color: Color) {
    drawLine(color, Offset(0f, size.height), Offset(size.width, size.height), AXIS_STROKE_PX)
    drawLine(color, Offset(0f, 0f), Offset(0f, size.height), AXIS_STROKE_PX)
}

@Composable
private fun ChartFrame(
    yLabels: Pair<String, String>,
    xLabels: Pair<String, String>,
    description: String,
    modifier: Modifier = Modifier,
    draw: DrawScope.() -> Unit,
) {
    val labelStyle = MaterialTheme.typography.labelSmall
    Column(modifier.fillMaxWidth().semantics { contentDescription = description }) {
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.height(CHART_HEIGHT).padding(end = 4.dp), verticalArrangement = Arrangement.SpaceBetween) {
                Text(yLabels.first, style = labelStyle)
                Text(yLabels.second, style = labelStyle)
            }
            Canvas(Modifier.weight(1f).height(CHART_HEIGHT), onDraw = draw)
        }
        Row(Modifier.fillMaxWidth()) {
            Spacer(Modifier.width(32.dp))
            Text(xLabels.first, style = labelStyle)
            Spacer(Modifier.weight(1f))
            Text(xLabels.second, style = labelStyle)
        }
    }
}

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
package org.meshtastic.feature.rangetest.ui.survey

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.site_survey_chart_title
import org.meshtastic.core.resources.site_survey_legend_noise
import org.meshtastic.core.resources.site_survey_legend_rssi
import org.meshtastic.feature.rangetest.survey.NoiseSample
import org.meshtastic.feature.rangetest.survey.SiteSurveyMonitor
import org.meshtastic.feature.rangetest.survey.SurveyReading

private const val GRID_STEP_DB = 10
private const val MIN_SPAN_DB = 30
private const val FLOOR_DBM = -140
private const val CEILING_DBM = -30
private const val EMPTY_LOW_DBM = -120
private const val EMPTY_HIGH_DBM = -90
private const val AXIS_LABEL_WIDTH_DP = 36
private const val DASH_ON = 6f
private const val DASH_OFF = 6f
private val ChartHeight = 160.dp

/** One line of the chart: (time, dBm) points in time order. */
private class Series(val points: List<Pair<Long, Int>>, val color: Color, val dashed: Boolean)

/**
 * RSSI of the beacon's packets and our radio's noise floor over the last [SiteSurveyMonitor.WINDOW_MS], on one dBm
 * axis: the gap between the two lines is the headroom the link has above the noise.
 */
@Composable
internal fun SignalChart(
    readings: List<SurveyReading>,
    noise: List<NoiseSample>,
    now: Long,
    modifier: Modifier = Modifier,
) {
    val rssiColor = MaterialTheme.colorScheme.primary
    val series =
        listOf(
            Series(readings.mapNotNull { r -> r.rssi?.let { r.timeMillis to it } }, rssiColor, dashed = false),
            Series(noise.map { it.timeMillis to it.noiseFloorDbm }, SurveyColors.Noise, dashed = true),
        )
    val measurer = rememberTextMeasurer()
    val grid = MaterialTheme.colorScheme.outlineVariant
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val title = stringResource(Res.string.site_survey_chart_title)

    Column(modifier.fillMaxWidth()) {
        Legend(rssiColor)
        Canvas(Modifier.fillMaxWidth().height(ChartHeight).semantics { contentDescription = title }) {
            val (low, high) = yRange(series)
            val plotWidth = size.width - AXIS_LABEL_WIDTH_DP.dp.toPx()
            drawGrid(low, high, plotWidth, grid, measurer, labelStyle)
            val start = now - SiteSurveyMonitor.WINDOW_MS
            series.forEach { drawSeries(it, start, low, high, plotWidth) }
        }
    }
}

@Composable
private fun Legend(rssiColor: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        LegendItem(rssiColor, stringResource(Res.string.site_survey_legend_rssi))
        LegendItem(SurveyColors.Noise, stringResource(Res.string.site_survey_legend_noise))
    }
}

@Composable
private fun LegendItem(color: Color, label: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = 14.dp, height = 4.dp).background(color, RoundedCornerShape(2.dp)))
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

/** A dBm range that holds every point, snapped to the grid and at least [MIN_SPAN_DB] tall. */
private fun yRange(series: List<Series>): Pair<Int, Int> {
    val values = series.flatMap { s -> s.points.map { it.second } }
    if (values.isEmpty()) return EMPTY_LOW_DBM to EMPTY_HIGH_DBM
    var low = values.min().floorDiv(GRID_STEP_DB) * GRID_STEP_DB
    var high = -((-values.max()).floorDiv(GRID_STEP_DB)) * GRID_STEP_DB
    // Widen evenly, a grid step at a time, so a steady signal is not drawn as wild swings.
    while (high - low < MIN_SPAN_DB) {
        low -= GRID_STEP_DB
        if (high - low < MIN_SPAN_DB) high += GRID_STEP_DB
    }
    return low.coerceAtLeast(FLOOR_DBM) to high.coerceAtMost(CEILING_DBM)
}

private fun DrawScope.yFor(value: Int, low: Int, high: Int): Float =
    size.height * (high - value) / (high - low).coerceAtLeast(1).toFloat()

private fun DrawScope.drawGrid(
    low: Int,
    high: Int,
    plotWidth: Float,
    color: Color,
    measurer: TextMeasurer,
    style: TextStyle,
) {
    var value = high
    while (value >= low) {
        val y = yFor(value, low, high)
        drawLine(color, Offset(0f, y), Offset(plotWidth, y), strokeWidth = 1f)
        val label = measurer.measure(value.toString(), style)
        val top = (y - label.size.height / 2f).coerceIn(0f, size.height - label.size.height)
        drawText(label, topLeft = Offset(plotWidth + 4.dp.toPx(), top))
        value -= GRID_STEP_DB
    }
}

private fun DrawScope.drawSeries(series: Series, start: Long, low: Int, high: Int, plotWidth: Float) {
    val visible = series.points.filter { it.first >= start }
    if (visible.isEmpty()) return
    val span = SiteSurveyMonitor.WINDOW_MS.toFloat()
    fun point(p: Pair<Long, Int>) = Offset(plotWidth * (p.first - start) / span, yFor(p.second, low, high))
    val path = Path()
    visible.forEachIndexed { i, p ->
        val o = point(p)
        if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
    }
    val effect = if (series.dashed) PathEffect.dashPathEffect(floatArrayOf(DASH_ON, DASH_OFF)) else null
    val width = 2.dp.toPx()
    drawPath(
        path,
        series.color,
        style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = effect),
    )
    // The newest point gets a dot, so a lone reading is visible too.
    drawCircle(series.color, radius = width * 2f, center = point(visible.last()))
}

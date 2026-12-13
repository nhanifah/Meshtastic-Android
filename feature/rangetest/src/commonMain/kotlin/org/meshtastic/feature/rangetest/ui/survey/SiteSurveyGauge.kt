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

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.common.util.NumberFormatter
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.site_survey_band_good
import org.meshtastic.core.resources.site_survey_band_marginal
import org.meshtastic.core.resources.site_survey_band_poor
import org.meshtastic.core.resources.site_survey_link_margin
import org.meshtastic.feature.rangetest.survey.MarginBand
import org.meshtastic.feature.rangetest.survey.SurveyMath
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal fun MarginBand.labelRes(): StringResource = when (this) {
    MarginBand.GOOD -> Res.string.site_survey_band_good
    MarginBand.MARGINAL -> Res.string.site_survey_band_marginal
    MarginBand.POOR -> Res.string.site_survey_band_poor
}

/** Formats a dB margin with one decimal and a sign, e.g. "+11.0 dB". */
internal fun formatMargin(marginDb: Float): String =
    (if (marginDb > 0f) "+" else "") + NumberFormatter.format(marginDb, 1) + " dB"

private const val GAUGE_ASPECT = 1.6f
private const val ARC_SWEEP = 180f
private const val ARC_START = 180f
private const val NEEDLE_LENGTH = 0.78f
private const val TRACK_WIDTH_FRACTION = 0.09f
private val GaugeMaxWidth = 320.dp

/**
 * Half-circle gauge of the link margin, painted red below [SurveyMath.MARGIN_MARGINAL_DB], amber up to
 * [SurveyMath.MARGIN_GOOD_DB] and green above, with the value and band written under the pivot. A null margin draws the
 * dial without a needle.
 */
@Composable
internal fun MarginGauge(marginDb: Float?, modifier: Modifier = Modifier) {
    val fraction by animateFloatAsState(marginDb?.let(SurveyMath::gaugeFraction) ?: 0f)
    val band = marginDb?.let(SurveyMath::band)
    val title = stringResource(Res.string.site_survey_link_margin)
    val value = marginDb?.let(::formatMargin) ?: "–"
    val bandLabel = band?.let { stringResource(it.labelRes()) }.orEmpty()
    val needle = MaterialTheme.colorScheme.onSurface
    val track = MaterialTheme.colorScheme.surfaceVariant

    Column(
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "$title: $value $bandLabel" },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.widthIn(max = GaugeMaxWidth).fillMaxWidth().aspectRatio(GAUGE_ASPECT)) {
            Canvas(Modifier.fillMaxWidth().aspectRatio(GAUGE_ASPECT).padding(8.dp)) {
                drawDial(track)
                if (marginDb != null) drawNeedle(fraction, needle)
            }
        }
        Text(value, style = MaterialTheme.typography.displaySmall)
        Text(
            if (bandLabel.isEmpty()) title else "$title · $bandLabel",
            style = MaterialTheme.typography.titleSmall,
            color = band?.let(SurveyColors::forBand) ?: MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun DrawScope.dialGeometry(): Triple<Offset, Float, Float> {
    val stroke = size.width * TRACK_WIDTH_FRACTION
    val radius = minOf(size.width / 2f, size.height) - stroke / 2f
    val center = Offset(size.width / 2f, size.height - stroke / 2f)
    return Triple(center, radius, stroke)
}

private fun DrawScope.drawDial(track: Color) {
    val (center, radius, stroke) = dialGeometry()
    val topLeft = Offset(center.x - radius, center.y - radius)
    val arcSize = Size(radius * 2f, radius * 2f)
    drawArc(track, ARC_START, ARC_SWEEP, false, topLeft, arcSize, style = Stroke(stroke))
    val marginal = SurveyMath.gaugeFraction(SurveyMath.MARGIN_MARGINAL_DB)
    val good = SurveyMath.gaugeFraction(SurveyMath.MARGIN_GOOD_DB)
    listOf(
        Triple(0f, marginal, SurveyColors.Poor),
        Triple(marginal, good, SurveyColors.Marginal),
        Triple(good, 1f, SurveyColors.Good),
    )
        .forEach { (from, to, color) ->
            drawArc(
                color = color,
                startAngle = ARC_START + from * ARC_SWEEP,
                sweepAngle = (to - from) * ARC_SWEEP,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(stroke),
            )
        }
}

private fun DrawScope.drawNeedle(fraction: Float, color: Color) {
    val (center, radius, stroke) = dialGeometry()
    val angle = PI * (1.0 - fraction)
    val length = radius * NEEDLE_LENGTH
    val tip = Offset(center.x + (length * cos(angle)).toFloat(), center.y - (length * sin(angle)).toFloat())
    drawLine(color, center, tip, strokeWidth = stroke / 3f, cap = StrokeCap.Round)
    drawCircle(color, radius = stroke / 2f, center = center)
}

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
@file:Suppress("TooManyFunctions")

package org.meshtastic.feature.rangetest.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.common.util.MeasurementSystem
import org.meshtastic.core.common.util.NumberFormatter
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.range_test_path_diffracted
import org.meshtastic.core.resources.range_test_path_direct_los
import org.meshtastic.core.resources.range_test_path_direct_terrain
import org.meshtastic.core.resources.range_test_path_penetration
import org.meshtastic.core.resources.range_test_path_reflected
import org.meshtastic.core.resources.range_test_path_scattered
import org.meshtastic.core.resources.range_test_prediction_assembling
import org.meshtastic.core.resources.range_test_prediction_assumptions
import org.meshtastic.core.resources.range_test_prediction_budget
import org.meshtastic.core.resources.range_test_prediction_calibrated
import org.meshtastic.core.resources.range_test_prediction_calibrating
import org.meshtastic.core.resources.range_test_prediction_cancel
import org.meshtastic.core.resources.range_test_prediction_close
import org.meshtastic.core.resources.range_test_prediction_coverage_progress
import org.meshtastic.core.resources.range_test_prediction_failed_error
import org.meshtastic.core.resources.range_test_prediction_failed_no_source
import org.meshtastic.core.resources.range_test_prediction_failed_no_tx
import org.meshtastic.core.resources.range_test_prediction_failed_osm
import org.meshtastic.core.resources.range_test_prediction_failed_outside
import org.meshtastic.core.resources.range_test_prediction_failed_terrain
import org.meshtastic.core.resources.range_test_prediction_heldout
import org.meshtastic.core.resources.range_test_prediction_inferred
import org.meshtastic.core.resources.range_test_prediction_insample
import org.meshtastic.core.resources.range_test_prediction_inspect_distance
import org.meshtastic.core.resources.range_test_prediction_inspect_fresnel
import org.meshtastic.core.resources.range_test_prediction_inspect_link
import org.meshtastic.core.resources.range_test_prediction_inspect_outside_training
import org.meshtastic.core.resources.range_test_prediction_inspect_path
import org.meshtastic.core.resources.range_test_prediction_inspect_rssi
import org.meshtastic.core.resources.range_test_prediction_inspect_title
import org.meshtastic.core.resources.range_test_prediction_inspect_unavailable
import org.meshtastic.core.resources.range_test_prediction_inspect_uncertainty
import org.meshtastic.core.resources.range_test_prediction_intro
import org.meshtastic.core.resources.range_test_prediction_layer
import org.meshtastic.core.resources.range_test_prediction_layer_margin
import org.meshtastic.core.resources.range_test_prediction_layer_median
import org.meshtastic.core.resources.range_test_prediction_layer_p10
import org.meshtastic.core.resources.range_test_prediction_layer_reception
import org.meshtastic.core.resources.range_test_prediction_layer_residual
import org.meshtastic.core.resources.range_test_prediction_layer_snr
import org.meshtastic.core.resources.range_test_prediction_layer_uncertainty
import org.meshtastic.core.resources.range_test_prediction_los
import org.meshtastic.core.resources.range_test_prediction_model_balanced
import org.meshtastic.core.resources.range_test_prediction_model_fast
import org.meshtastic.core.resources.range_test_prediction_model_parametric
import org.meshtastic.core.resources.range_test_prediction_models
import org.meshtastic.core.resources.range_test_prediction_nlos
import org.meshtastic.core.resources.range_test_prediction_not_proven
import org.meshtastic.core.resources.range_test_prediction_osm_attribution
import org.meshtastic.core.resources.range_test_prediction_osm_cached
import org.meshtastic.core.resources.range_test_prediction_osm_downloaded
import org.meshtastic.core.resources.range_test_prediction_osm_info
import org.meshtastic.core.resources.range_test_prediction_osm_progress
import org.meshtastic.core.resources.range_test_prediction_profile
import org.meshtastic.core.resources.range_test_prediction_profile_desc
import org.meshtastic.core.resources.range_test_prediction_pvm
import org.meshtastic.core.resources.range_test_prediction_pvm_desc
import org.meshtastic.core.resources.range_test_prediction_recompute
import org.meshtastic.core.resources.range_test_prediction_setup
import org.meshtastic.core.resources.range_test_prediction_setup_osm
import org.meshtastic.core.resources.range_test_prediction_start
import org.meshtastic.core.resources.range_test_prediction_tap_hint
import org.meshtastic.core.resources.range_test_prediction_terrain_progress
import org.meshtastic.core.resources.range_test_prediction_too_few
import org.meshtastic.core.resources.range_test_prediction_trace_buildings
import org.meshtastic.core.resources.range_test_prediction_trace_buildings_desc
import org.meshtastic.core.resources.range_test_prediction_use_osm
import org.meshtastic.core.resources.range_test_prediction_use_osm_desc
import org.meshtastic.core.resources.range_test_prediction_warnings
import org.meshtastic.core.rfsim.engine.SimulationMode
import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.feature.rangetest.analysis.ChartPoint
import org.meshtastic.feature.rangetest.prediction.PredictionColors
import org.meshtastic.feature.rangetest.prediction.PredictionFailure
import org.meshtastic.feature.rangetest.prediction.PredictionInspection
import org.meshtastic.feature.rangetest.prediction.PredictionLayer
import org.meshtastic.feature.rangetest.prediction.PredictionOptions
import org.meshtastic.feature.rangetest.prediction.PredictionStatus
import org.meshtastic.feature.rangetest.prediction.PredictionSummary
import org.meshtastic.feature.rangetest.prediction.PredictionUiState
import org.meshtastic.feature.rangetest.prediction.ProfileSeries
import org.meshtastic.feature.rangetest.prediction.ResidualStats
import kotlin.math.roundToInt

private val CHART_HEIGHT = 160.dp
private const val PERCENT = 100
private const val DOT_RADIUS_PX = 3.5f
private const val DOT_ALPHA = 0.6f
private const val LINE_PX = 2f
private const val DASH_ALPHA = 0.7f
private val SurfaceColor = Color(0xFF8D6E63)
private val GroundColor = Color(0xFF5D4037)
private val LosColor = Color(0xFF1E88E5)
private val FresnelColor = Color(0xFFFB8C00)

/** Everything the panel shows in the prediction view. */
@Composable
internal fun PredictionPanel(
    state: PredictionUiState,
    units: MeasurementSystem,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    onLayer: (PredictionLayer) -> Unit,
    onCloseInspection: () -> Unit,
    onUseOsm: (Boolean) -> Unit,
    onTraceBuildings: (Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!state.status.running) OptionsBlock(state.options, onUseOsm, onTraceBuildings)
        StatusBlock(state.status, onStart, onCancel)
        val summary = state.summary
        if (state.status == PredictionStatus.Ready && summary != null) {
            LayerSelector(state.layer, onLayer)
            PredictionLegend(state.layer)
            Text(stringResource(Res.string.range_test_prediction_tap_hint), style = MaterialTheme.typography.bodySmall)
            state.inspection?.let { InspectionCard(it, units, onCloseInspection) }
            if (state.inspectionUnavailable) {
                Text(stringResource(Res.string.range_test_prediction_inspect_unavailable))
            }
            SummaryCard(summary, units)
        }
    }
}

/** The OSM consent and the building-tracing switch; they apply to the next run. */
@Composable
private fun OptionsBlock(options: PredictionOptions, onUseOsm: (Boolean) -> Unit, onTraceBuildings: (Boolean) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OptionRow(
            title = stringResource(Res.string.range_test_prediction_use_osm),
            description = stringResource(Res.string.range_test_prediction_use_osm_desc),
            checked = options.useOsm,
            enabled = true,
            onChange = onUseOsm,
        )
        OptionRow(
            title = stringResource(Res.string.range_test_prediction_trace_buildings),
            description = stringResource(Res.string.range_test_prediction_trace_buildings_desc),
            checked = options.parametricBuildings,
            enabled = options.useOsm,
            onChange = onTraceBuildings,
        )
    }
}

@Composable
private fun OptionRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(description, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun StatusBlock(status: PredictionStatus, onStart: () -> Unit, onCancel: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (status) {
            PredictionStatus.Idle -> {
                Text(stringResource(Res.string.range_test_prediction_intro), style = MaterialTheme.typography.bodySmall)
                Button(onClick = onStart) { Text(stringResource(Res.string.range_test_prediction_start)) }
            }

            is PredictionStatus.Terrain ->
                Progress(
                    stringResource(Res.string.range_test_prediction_terrain_progress, status.done, status.total),
                    if (status.total > 0) status.done.toFloat() / status.total else null,
                    onCancel,
                )

            PredictionStatus.Osm ->
                Progress(stringResource(Res.string.range_test_prediction_osm_progress), null, onCancel)

            PredictionStatus.Assembling ->
                Progress(stringResource(Res.string.range_test_prediction_assembling), null, onCancel)

            PredictionStatus.Calibrating ->
                Progress(stringResource(Res.string.range_test_prediction_calibrating), null, onCancel)

            is PredictionStatus.Coverage ->
                Progress(
                    stringResource(
                        Res.string.range_test_prediction_coverage_progress,
                        "${(status.fraction * PERCENT).roundToInt()} %",
                    ),
                    status.fraction,
                    onCancel,
                )

            PredictionStatus.Ready ->
                OutlinedButton(onClick = onStart) { Text(stringResource(Res.string.range_test_prediction_recompute)) }

            is PredictionStatus.Failed -> {
                Text(stringResource(failureText(status.failure)), color = MaterialTheme.colorScheme.error)
                Button(onClick = onStart) { Text(stringResource(Res.string.range_test_prediction_start)) }
            }
        }
    }
}

@Composable
private fun Progress(label: String, fraction: Float?, onCancel: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label)
        if (fraction == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        }
        TextButton(onClick = onCancel) { Text(stringResource(Res.string.range_test_prediction_cancel)) }
    }
}

private fun failureText(f: PredictionFailure): StringResource = when (f) {
    PredictionFailure.NO_SOURCE -> Res.string.range_test_prediction_failed_no_source
    PredictionFailure.NO_TRANSMITTER -> Res.string.range_test_prediction_failed_no_tx
    PredictionFailure.TERRAIN_UNAVAILABLE -> Res.string.range_test_prediction_failed_terrain
    PredictionFailure.OSM_UNAVAILABLE -> Res.string.range_test_prediction_failed_osm
    PredictionFailure.OUTSIDE_TERRAIN -> Res.string.range_test_prediction_failed_outside
    PredictionFailure.ERROR -> Res.string.range_test_prediction_failed_error
}

internal fun layerLabel(layer: PredictionLayer): StringResource = when (layer) {
    PredictionLayer.MEDIAN_RSSI -> Res.string.range_test_prediction_layer_median
    PredictionLayer.P10_RSSI -> Res.string.range_test_prediction_layer_p10
    PredictionLayer.SNR -> Res.string.range_test_prediction_layer_snr
    PredictionLayer.RECEPTION -> Res.string.range_test_prediction_layer_reception
    PredictionLayer.MARGIN -> Res.string.range_test_prediction_layer_margin
    PredictionLayer.UNCERTAINTY -> Res.string.range_test_prediction_layer_uncertainty
    PredictionLayer.RESIDUAL -> Res.string.range_test_prediction_layer_residual
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LayerSelector(selected: PredictionLayer, onLayer: (PredictionLayer) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(Res.string.range_test_prediction_layer), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PredictionLayer.entries.forEach { layer ->
                FilterChip(
                    selected = layer == selected,
                    onClick = { onLayer(layer) },
                    label = { Text(stringResource(layerLabel(layer))) },
                )
            }
        }
    }
}

@Composable
private fun PredictionLegend(layer: PredictionLayer) {
    val colors = remember(layer) { PredictionColors.legend(layer).map { Color(it) } }
    val (low, high) = layer.rangeLabels()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(layerLabel(layer)), style = MaterialTheme.typography.titleSmall)
        Box(
            Modifier.fillMaxWidth()
                .height(12.dp)
                .background(Brush.horizontalGradient(colors), RoundedCornerShape(6.dp))
                .semantics { contentDescription = "$low – $high" },
        )
        Row(Modifier.fillMaxWidth()) {
            Text(low, style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.weight(1f))
            if (layer.diverging) Text(layer.label(0.0), style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.weight(1f))
            Text(high, style = MaterialTheme.typography.labelSmall)
        }
    }
}

private const val BYTES_PER_MB = 1_048_576f

private fun megabytes(bytes: Long): String = "${NumberFormatter.format(bytes / BYTES_PER_MB, 1)} MB"

private fun db(v: Double, decimals: Int = 1): String = "${NumberFormatter.format(v.toFloat(), decimals)} dB"

private fun dbm(v: Double): String = "${NumberFormatter.format(v.toFloat(), 0)} dBm"

private fun signedDb(v: Double): String = (if (v > 0) "+" else "") + db(v)

@Composable
private fun SummaryCard(s: PredictionSummary, units: MeasurementSystem) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val headline =
                when {
                    s.calibrationApplied -> stringResource(Res.string.range_test_prediction_calibrated)
                    s.verdict == null -> stringResource(Res.string.range_test_prediction_too_few, s.inSample?.n ?: 0)
                    else -> stringResource(Res.string.range_test_prediction_not_proven)
                }
            Text(headline, style = MaterialTheme.typography.bodyMedium)
            ModelLines(s)
            s.heldOut?.let { Text(statsLine(Res.string.range_test_prediction_heldout, it, withN = true)) }
            s.inSample?.let {
                Text(
                    statsLine(Res.string.range_test_prediction_insample, it, withN = false),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (s.scores.isNotEmpty()) {
                Text(
                    stringResource(Res.string.range_test_prediction_models),
                    style = MaterialTheme.typography.titleSmall,
                )
                s.scores.forEach { Text("${it.model}: ${db(it.rssi.maeDb)} (n = ${it.rssi.n})") }
            }
            if (s.chart.isNotEmpty()) {
                Text(stringResource(Res.string.range_test_prediction_pvm), style = MaterialTheme.typography.titleSmall)
                PredictedVsMeasured(s.chart, stringResource(Res.string.range_test_prediction_pvm_desc, s.chart.size))
            }
            Text(
                stringResource(
                    if (s.bareEarth) {
                        Res.string.range_test_prediction_setup_osm
                    } else {
                        Res.string.range_test_prediction_setup
                    },
                    formatDistance(s.radiusM, units),
                    formatDistance(s.cellSizeM, units),
                    s.terrainTiles,
                    s.terrainDownloaded,
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            if (s.budgetExhausted) Text(stringResource(Res.string.range_test_prediction_budget))
            Notes(Res.string.range_test_prediction_inferred, s.inferred)
            Notes(Res.string.range_test_prediction_assumptions, s.assumptions)
            Notes(Res.string.range_test_prediction_warnings, s.warnings)
        }
    }
}

/** Which physics is drawn and, with OSM, what the scene took from it (with the ODbL attribution). */
@Composable
private fun ModelLines(s: PredictionSummary) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            stringResource(
                when {
                    s.mode != SimulationMode.FAST -> Res.string.range_test_prediction_model_balanced
                    s.parametricBuildings -> Res.string.range_test_prediction_model_parametric
                    else -> Res.string.range_test_prediction_model_fast
                },
            ),
            style = MaterialTheme.typography.bodySmall,
        )
        s.osmBuildings?.let { n ->
            val how =
                if (s.osmFromCache == true) {
                    stringResource(Res.string.range_test_prediction_osm_cached)
                } else {
                    stringResource(Res.string.range_test_prediction_osm_downloaded, megabytes(s.osmBytes ?: 0L))
                }
            Text(
                stringResource(Res.string.range_test_prediction_osm_info, n, how),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                stringResource(Res.string.range_test_prediction_osm_attribution),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@Composable
private fun statsLine(res: StringResource, r: ResidualStats, withN: Boolean): String = if (withN) {
    stringResource(res, db(r.maeDb), signedDb(r.biasDb), r.n)
} else {
    stringResource(res, db(r.maeDb), signedDb(r.biasDb))
}

/** Engine provenance text (English, technical) listed verbatim: it names exactly what was assumed. */
@Composable
private fun Notes(title: StringResource, lines: List<String>) {
    if (lines.isEmpty()) return
    Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
    lines.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
}

/** Measured (x) against predicted (y) on one shared dBm range, with the 1:1 diagonal. */
@Composable
private fun PredictedVsMeasured(points: List<ChartPoint>, description: String) {
    val dot = MaterialTheme.colorScheme.primary
    val axis = MaterialTheme.colorScheme.onSurfaceVariant
    val lo = points.minOf { minOf(it.x, it.y) }
    val hi = points.maxOf { maxOf(it.x, it.y) }
    val span = (hi - lo).coerceAtLeast(1.0)
    Column(Modifier.fillMaxWidth().semantics { contentDescription = description }) {
        Canvas(Modifier.fillMaxWidth().height(CHART_HEIGHT)) {
            val side = minOf(size.width, size.height)
            fun px(v: Double) = ((v - lo) / span * side).toFloat()
            drawLine(axis, Offset(0f, side), Offset(side, side), LINE_PX)
            drawLine(axis, Offset(0f, 0f), Offset(0f, side), LINE_PX)
            drawLine(axis.copy(alpha = DASH_ALPHA), Offset(0f, side), Offset(side, 0f), LINE_PX)
            points.forEach { p ->
                drawCircle(dot.copy(alpha = DOT_ALPHA), DOT_RADIUS_PX, Offset(px(p.x), side - px(p.y)))
            }
        }
        Row(Modifier.fillMaxWidth()) {
            Text(dbm(lo), style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.width(8.dp))
            Text(dbm(hi), style = MaterialTheme.typography.labelSmall)
        }
    }
}

private fun mechanismLabel(t: PathType?): StringResource? = when (t) {
    PathType.DIRECT_LOS -> Res.string.range_test_path_direct_los

    PathType.DIRECT_OBSTRUCTED_TERRAIN -> Res.string.range_test_path_direct_terrain

    PathType.DIFFRACTED -> Res.string.range_test_path_diffracted

    PathType.PENETRATION -> Res.string.range_test_path_penetration

    PathType.REFLECTED_1,
    PathType.REFLECTED_2,
    -> Res.string.range_test_path_reflected

    PathType.DIFFUSE_SCATTER -> Res.string.range_test_path_scattered

    null -> null
}

@Composable
private fun InspectionCard(i: PredictionInspection, units: MeasurementSystem, onClose: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(Res.string.range_test_prediction_inspect_title),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onClose) { Text(stringResource(Res.string.range_test_prediction_close)) }
            }
            Text(
                stringResource(
                    Res.string.range_test_prediction_inspect_distance,
                    formatDistance(i.distanceM, units),
                    i.bearingDeg.roundToInt(),
                ),
            )
            Text(
                stringResource(
                    Res.string.range_test_prediction_inspect_rssi,
                    dbm(i.medianRssiDbm),
                    dbm(i.p10RssiDbm),
                    dbm(i.p90RssiDbm),
                ),
            )
            Text(
                stringResource(
                    Res.string.range_test_prediction_inspect_link,
                    db(i.snrDb),
                    signedDb(i.marginDb),
                    "${(i.receptionProbability * PERCENT).roundToInt()} %",
                ),
            )
            Text(
                stringResource(
                    Res.string.range_test_prediction_inspect_uncertainty,
                    db(i.uncertaintyDb),
                    signedDb(i.calibrationCorrectionDb),
                ),
            )
            val mechanism = mechanismLabel(i.mechanism)?.let { stringResource(it) } ?: "—"
            val los =
                stringResource(
                    if (i.lineOfSight) Res.string.range_test_prediction_los else Res.string.range_test_prediction_nlos,
                )
            Text(stringResource(Res.string.range_test_prediction_inspect_path, mechanism, los))
            i.fresnelClearanceRatio?.let {
                Text(
                    stringResource(
                        Res.string.range_test_prediction_inspect_fresnel,
                        "${(it * PERCENT).roundToInt()} %",
                    ),
                )
            }
            if (i.trainingSupported == false) {
                Text(
                    stringResource(Res.string.range_test_prediction_inspect_outside_training),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            i.profile?.let { ProfileChart(it) }
        }
    }
}

/** Ground, surface (roofs/canopy in the DSM), the LOS line and the lower edge of the first Fresnel zone. */
@Composable
private fun ProfileChart(p: ProfileSeries) {
    if (p.distanceM.size < 2) return
    Column {
        val description = stringResource(Res.string.range_test_prediction_profile_desc)
        Text(stringResource(Res.string.range_test_prediction_profile), style = MaterialTheme.typography.titleSmall)
        Canvas(Modifier.fillMaxWidth().height(CHART_HEIGHT).semantics { contentDescription = description }) {
            val all = p.terrainM + p.surfaceM + p.losM + p.fresnelLowerM
            val lo = all.filter { it.isFinite() }.minOrNull() ?: return@Canvas
            val hi = all.filter { it.isFinite() }.maxOrNull() ?: return@Canvas
            val ySpan = (hi - lo).coerceAtLeast(1.0)
            val xSpan = p.distanceM.last().coerceAtLeast(1.0)
            fun x(k: Int) = (p.distanceM[k] / xSpan * size.width).toFloat()
            fun y(v: Double) = (size.height - (v - lo) / ySpan * size.height).toFloat()
            fill(p.surfaceM, ::x, ::y, SurfaceColor.copy(alpha = 0.5f))
            fill(p.terrainM, ::x, ::y, GroundColor)
            line(p.losM, ::x, ::y, LosColor)
            line(p.fresnelLowerM, ::x, ::y, FresnelColor)
        }
    }
}

private fun DrawScope.fill(v: DoubleArray, x: (Int) -> Float, y: (Double) -> Float, color: Color) {
    val path =
        Path().apply {
            moveTo(x(0), size.height)
            v.indices.forEach { lineTo(x(it), y(v[it])) }
            lineTo(x(v.size - 1), size.height)
            close()
        }
    drawPath(path, color)
}

private fun DrawScope.line(v: DoubleArray, x: (Int) -> Float, y: (Double) -> Float, color: Color) {
    val path =
        Path().apply {
            moveTo(x(0), y(v[0]))
            for (k in 1 until v.size) lineTo(x(k), y(v[k]))
        }
    drawPath(path, color, style = Stroke(width = LINE_PX))
}

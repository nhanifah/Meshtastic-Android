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

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.cancel
import org.meshtastic.core.resources.save
import org.meshtastic.core.resources.site_survey_delete_spot
import org.meshtastic.core.resources.site_survey_rename_spot
import org.meshtastic.core.resources.site_survey_spot_detail
import org.meshtastic.core.resources.site_survey_spot_name
import org.meshtastic.core.resources.site_survey_spots_empty
import org.meshtastic.core.resources.site_survey_spots_no_position
import org.meshtastic.core.resources.site_survey_spots_plot_title
import org.meshtastic.core.resources.site_survey_spots_ranked
import org.meshtastic.core.ui.icon.Delete
import org.meshtastic.core.ui.icon.Edit
import org.meshtastic.core.ui.icon.MeshtasticIcons
import org.meshtastic.feature.rangetest.survey.SurveyMath
import org.meshtastic.feature.rangetest.survey.SurveySpot
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

private const val METERS_PER_DEGREE = 111_320.0
private const val DEGREES_TO_RADIANS = PI / 180.0
private const val PLOT_PADDING_FRACTION = 0.12f
private const val MIN_PLOT_SPAN_M = 20.0
private val PlotHeight = 180.dp
private val RankSize = 28.dp

/** The Spots tab: where each saved spot was measured, and the spots ranked by link margin. */
@Composable
internal fun SpotsTab(
    spots: List<SurveySpot>,
    onRename: (Long, String) -> Unit,
    onDelete: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var renaming by remember { mutableStateOf<SurveySpot?>(null) }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (spots.isEmpty()) {
            item {
                Text(
                    stringResource(Res.string.site_survey_spots_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.widthIn(max = SurveyContentMaxWidth),
                )
            }
        } else {
            item { SpotPlot(spots, Modifier.widthIn(max = SurveyContentMaxWidth)) }
            item {
                Text(
                    stringResource(Res.string.site_survey_spots_ranked),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.widthIn(max = SurveyContentMaxWidth).fillMaxWidth().padding(top = 8.dp),
                )
            }
            itemsIndexed(spots, key = { _, spot -> spot.id }) { index, spot ->
                SpotRow(
                    rank = index + 1,
                    spot = spot,
                    onRename = { renaming = spot },
                    onDelete = { onDelete(spot.id) },
                    modifier = Modifier.widthIn(max = SurveyContentMaxWidth),
                )
            }
        }
    }
    renaming?.let { spot ->
        NameDialog(
            title = stringResource(Res.string.site_survey_rename_spot),
            initial = spot.name,
            onDismiss = { renaming = null },
            onConfirm = { name ->
                renaming = null
                onRename(spot.id, name)
            },
        )
    }
}

@Composable
private fun SpotRow(
    rank: Int,
    spot: SurveySpot,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val color = spot.marginDb?.let { SurveyColors.forBand(SurveyMath.band(it)) } ?: MaterialTheme.colorScheme.outline
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(
            Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.size(RankSize).semantics { contentDescription = "#$rank" },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(RankSize)) { drawCircle(color) }
                Text(rank.toString(), style = MaterialTheme.typography.labelLarge, color = Color.Black)
            }
            Column(Modifier.weight(1f)) {
                Text(spot.name, style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(
                        Res.string.site_survey_spot_detail,
                        spot.noiseFloor?.let { "$it dBm" } ?: "–",
                        spot.lossPercent?.let { "$it%" } ?: "–",
                        spot.readings,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedCard(border = BorderStroke(1.dp, color)) {
                Text(
                    spot.marginDb?.let(::formatMargin) ?: "–",
                    style = MaterialTheme.typography.labelLarge,
                    color = color,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            IconButton(onClick = onRename) {
                Icon(MeshtasticIcons.Edit, contentDescription = stringResource(Res.string.site_survey_rename_spot))
            }
            IconButton(onClick = onDelete) {
                Icon(MeshtasticIcons.Delete, contentDescription = stringResource(Res.string.site_survey_delete_spot))
            }
        }
    }
}

/**
 * Where the spots were measured, as a scaled plan view (north up, metres east and north of their centre). It shows the
 * spots relative to each other without a map engine, so it draws the same on every platform.
 */
@Composable
private fun SpotPlot(spots: List<SurveySpot>, modifier: Modifier = Modifier) {
    val placed = spots.mapIndexedNotNull { index, spot ->
        val lat = spot.latitude ?: return@mapIndexedNotNull null
        val lon = spot.longitude ?: return@mapIndexedNotNull null
        PlacedSpot(index + 1, lat, lon, spot.marginDb)
    }
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = Color.Black, fontWeight = FontWeight.Bold)
    val background = MaterialTheme.colorScheme.surfaceContainerHighest
    SurveyCard(modifier) {
        Text(stringResource(Res.string.site_survey_spots_plot_title), style = MaterialTheme.typography.titleSmall)
        if (placed.isNotEmpty()) {
            Canvas(Modifier.fillMaxWidth().height(PlotHeight)) {
                drawRect(background)
                drawSpots(placed, measurer, labelStyle)
            }
        }
        if (placed.size < spots.size) {
            Text(stringResource(Res.string.site_survey_spots_no_position), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** A spot that has a position, with its rank in the list. */
private class PlacedSpot(val rank: Int, val latitude: Double, val longitude: Double, val marginDb: Float?)

private fun DrawScope.drawSpots(spots: List<PlacedSpot>, measurer: TextMeasurer, style: TextStyle) {
    val lat0 = spots.map { it.latitude }.average()
    val lon0 = spots.map { it.longitude }.average()
    val metersPerLon = METERS_PER_DEGREE * cos(lat0 * DEGREES_TO_RADIANS)
    val points = spots.map { s ->
        s to
            Offset(((s.longitude - lon0) * metersPerLon).toFloat(), ((s.latitude - lat0) * METERS_PER_DEGREE).toFloat())
    }
    val span =
        maxOf(
            MIN_PLOT_SPAN_M.toFloat(),
            points.maxOf { abs(it.second.x) } * 2,
            points.maxOf { abs(it.second.y) } * 2,
        )
    val usable = minOf(size.width, size.height) * (1f - 2 * PLOT_PADDING_FRACTION)
    val scale = usable / span
    val radius = 11.dp.toPx()
    // Worst first, so the best spot is drawn on top where spots overlap.
    points
        .sortedByDescending { it.first.rank }
        .forEach { (spot, p) ->
            val center = Offset(size.width / 2f + p.x * scale, size.height / 2f - p.y * scale)
            val color = spot.marginDb?.let { SurveyColors.forBand(SurveyMath.band(it)) } ?: Color.Gray
            drawCircle(color, radius, center)
            val label = measurer.measure(spot.rank.toString(), style)
            drawText(label, topLeft = Offset(center.x - label.size.width / 2f, center.y - label.size.height / 2f))
        }
}

/** A dialog asking for a name, used to save and to rename a spot. */
@Composable
internal fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                label = { Text(stringResource(Res.string.site_survey_spot_name)) },
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) {
                Text(stringResource(Res.string.save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.cancel)) } },
    )
}

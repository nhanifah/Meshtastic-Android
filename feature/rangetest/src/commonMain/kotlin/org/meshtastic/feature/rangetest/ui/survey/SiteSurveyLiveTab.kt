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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.common.util.NumberFormatter
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.site_survey_change_beacon
import org.meshtastic.core.resources.site_survey_chart_empty
import org.meshtastic.core.resources.site_survey_chart_hint
import org.meshtastic.core.resources.site_survey_chart_title
import org.meshtastic.core.resources.site_survey_hint_clear_body
import org.meshtastic.core.resources.site_survey_hint_clear_title
import org.meshtastic.core.resources.site_survey_hint_desense_body
import org.meshtastic.core.resources.site_survey_hint_desense_title
import org.meshtastic.core.resources.site_survey_hint_noisy_body
import org.meshtastic.core.resources.site_survey_hint_noisy_title
import org.meshtastic.core.resources.site_survey_hint_unknown
import org.meshtastic.core.resources.site_survey_last_heard
import org.meshtastic.core.resources.site_survey_no_nodes
import org.meshtastic.core.resources.site_survey_noise_floor
import org.meshtastic.core.resources.site_survey_packet_loss
import org.meshtastic.core.resources.site_survey_pick_beacon_body
import org.meshtastic.core.resources.site_survey_pick_beacon_title
import org.meshtastic.core.resources.site_survey_reset
import org.meshtastic.core.resources.site_survey_rssi
import org.meshtastic.core.resources.site_survey_snr
import org.meshtastic.core.resources.site_survey_waiting
import org.meshtastic.feature.rangetest.RangeTestNodeOption
import org.meshtastic.feature.rangetest.survey.InterferenceHint
import org.meshtastic.feature.rangetest.survey.SiteSurveyLiveState
import org.meshtastic.feature.rangetest.survey.SurveySummary
import org.meshtastic.feature.rangetest.ui.rememberTickingNow

private const val MILLIS_PER_SECOND = 1000L
internal val SurveyContentMaxWidth = 640.dp

/** The Live tab: a beacon picker until one is chosen, then the gauge, the figures, the chart and the hint. */
@Composable
internal fun LiveTab(
    live: SiteSurveyLiveState,
    summary: SurveySummary?,
    nodes: List<RangeTestNodeOption>,
    onPickBeacon: (RangeTestNodeOption) -> Unit,
    onChangeBeacon: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!live.isRunning) {
        BeaconPicker(nodes, onPickBeacon, modifier)
        return
    }
    val now by rememberTickingNow()
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        // Room at the bottom for the floating "Save this spot" button.
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item { HeardChip(live, now, Modifier.widthIn(max = SurveyContentMaxWidth)) }
        item { MarginGauge(summary?.marginDb, Modifier.widthIn(max = SurveyContentMaxWidth)) }
        item { Figures(summary, Modifier.widthIn(max = SurveyContentMaxWidth)) }
        item {
            SurveyCard(Modifier.widthIn(max = SurveyContentMaxWidth)) {
                Text(stringResource(Res.string.site_survey_chart_title), style = MaterialTheme.typography.titleSmall)
                if (live.readings.isEmpty() && live.noise.isEmpty()) {
                    Text(stringResource(Res.string.site_survey_chart_empty), style = MaterialTheme.typography.bodySmall)
                } else {
                    SignalChart(live.readings, live.noise, now)
                    Text(stringResource(Res.string.site_survey_chart_hint), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item { HintCard(summary?.hint ?: InterferenceHint.UNKNOWN, Modifier.widthIn(max = SurveyContentMaxWidth)) }
        item {
            Row(
                Modifier.widthIn(max = SurveyContentMaxWidth).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = onReset, modifier = Modifier.weight(1f)) {
                    Text(stringResource(Res.string.site_survey_reset))
                }
                OutlinedButton(onClick = onChangeBeacon, modifier = Modifier.weight(1f)) {
                    Text(stringResource(Res.string.site_survey_change_beacon))
                }
            }
        }
    }
}

@Composable
private fun HeardChip(live: SiteSurveyLiveState, now: Long, modifier: Modifier = Modifier) {
    val heardAt = live.lastHeardAt
    val text =
        if (heardAt == null) {
            stringResource(Res.string.site_survey_waiting)
        } else {
            stringResource(
                Res.string.site_survey_last_heard,
                ((now - heardAt) / MILLIS_PER_SECOND).toInt().coerceAtLeast(0),
                live.readings.size,
            )
        }
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
private fun Figures(summary: SurveySummary?, modifier: Modifier = Modifier) {
    val dash = "–"
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Figure(
            stringResource(Res.string.site_survey_rssi),
            summary?.rssi?.let { "$it dBm" } ?: dash,
            Modifier.weight(1f),
        )
        Figure(
            stringResource(Res.string.site_survey_snr),
            summary?.snr?.let { NumberFormatter.format(it, 1) + " dB" } ?: dash,
            Modifier.weight(1f),
        )
        Figure(
            stringResource(Res.string.site_survey_noise_floor),
            summary?.noiseFloor?.let { "$it dBm" } ?: dash,
            Modifier.weight(1f),
        )
        Figure(
            stringResource(Res.string.site_survey_packet_loss),
            summary?.lossPercent?.let { "$it%" } ?: dash,
            Modifier.weight(1f),
        )
    }
}

@Composable
private fun Figure(label: String, value: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            Text(value, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        }
    }
}

@Composable
private fun HintCard(hint: InterferenceHint, modifier: Modifier = Modifier) {
    val (title, body, color) =
        when (hint) {
            InterferenceHint.UNKNOWN ->
                Triple(stringResource(Res.string.site_survey_hint_unknown), null, MaterialTheme.colorScheme.outline)

            InterferenceHint.CLEAR ->
                Triple(
                    stringResource(Res.string.site_survey_hint_clear_title),
                    stringResource(Res.string.site_survey_hint_clear_body),
                    SurveyColors.Good,
                )

            InterferenceHint.NOISY ->
                Triple(
                    stringResource(Res.string.site_survey_hint_noisy_title),
                    stringResource(Res.string.site_survey_hint_noisy_body),
                    SurveyColors.Marginal,
                )

            InterferenceHint.DESENSE ->
                Triple(
                    stringResource(Res.string.site_survey_hint_desense_title),
                    stringResource(Res.string.site_survey_hint_desense_body),
                    SurveyColors.Poor,
                )
        }
    OutlinedCard(modifier = modifier.fillMaxWidth(), border = BorderStroke(1.dp, color)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            body?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/** A plain tonal card with padded, spaced content. */
@Composable
internal fun SurveyCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
private fun BeaconPicker(
    nodes: List<RangeTestNodeOption>,
    onPick: (RangeTestNodeOption) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item {
            Column(Modifier.widthIn(max = SurveyContentMaxWidth).padding(bottom = 12.dp)) {
                Text(
                    stringResource(Res.string.site_survey_pick_beacon_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    stringResource(Res.string.site_survey_pick_beacon_body),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (nodes.isEmpty()) {
            item {
                Text(stringResource(Res.string.site_survey_no_nodes), Modifier.widthIn(max = SurveyContentMaxWidth))
            }
        }
        items(nodes, key = { it.num }) { node ->
            Column(Modifier.widthIn(max = SurveyContentMaxWidth).fillMaxWidth().clickable { onPick(node) }) {
                Column(Modifier.padding(vertical = 12.dp)) {
                    Text(node.name, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        node.id,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider()
            }
        }
    }
}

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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.common.util.NumberFormatter
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.cancel
import org.meshtastic.core.resources.site_survey_legend_clean
import org.meshtastic.core.resources.site_survey_legend_marginal
import org.meshtastic.core.resources.site_survey_legend_noisy
import org.meshtastic.core.resources.site_survey_scan_again
import org.meshtastic.core.resources.site_survey_scan_chart_title
import org.meshtastic.core.resources.site_survey_scan_error_cancelled
import org.meshtastic.core.resources.site_survey_scan_error_failed
import org.meshtastic.core.resources.site_survey_scan_error_reconnect
import org.meshtastic.core.resources.site_survey_scan_intro
import org.meshtastic.core.resources.site_survey_scan_not_scannable
import org.meshtastic.core.resources.site_survey_scan_progress
import org.meshtastic.core.resources.site_survey_scan_spread
import org.meshtastic.core.resources.site_survey_scan_start
import org.meshtastic.core.resources.site_survey_scan_stop
import org.meshtastic.core.resources.site_survey_slot_best
import org.meshtastic.core.resources.site_survey_slot_current
import org.meshtastic.core.resources.site_survey_use_slot
import org.meshtastic.core.resources.site_survey_use_slot_body
import org.meshtastic.core.resources.site_survey_use_slot_title
import org.meshtastic.feature.rangetest.survey.ScanError
import org.meshtastic.feature.rangetest.survey.SiteSurveyScanState
import org.meshtastic.feature.rangetest.survey.SlotNoise
import org.meshtastic.feature.rangetest.survey.SurveyMath
import org.meshtastic.feature.rangetest.survey.SurveyRadioPlan

/** A slot this close (dB) to the quietest one counts as clean. */
private const val CLEAN_WITHIN_DB = 3

/** A slot this close (dB) to the quietest one counts as marginal; anything noisier is noisy. */
private const val MARGINAL_WITHIN_DB = 8

/** Bars span this many dB above the quietest slot, so the differences between slots stay readable. */
private const val BAR_SPAN_DB = 25f

/** Spread (dB) between the quietest and noisiest slot worth pointing out. */
private const val NOTABLE_SPREAD_DB = 6
private const val FREQUENCY_DECIMALS = 3

/** The quietest slot still shows a sliver of bar. */
private const val MIN_BAR_FRACTION = 0.04f
private val BarHeight = 12.dp
private val FrequencyWidth = 64.dp

/** The Channel scan tab: what the scan does, its progress, and the noise floor of every slot. */
@Composable
internal fun ScanTab(
    scan: SiteSurveyScanState,
    plan: SurveyRadioPlan?,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onUseSlot: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmSlot by remember { mutableStateOf<Int?>(null) }
    val best = SurveyMath.quietestSlot(scan.results)
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item { ScanIntro(scan, plan, onStart, onStop, Modifier.widthIn(max = SurveyContentMaxWidth)) }
        scan.error?.let { error -> item { ScanErrorText(error, Modifier.widthIn(max = SurveyContentMaxWidth)) } }
        if (scan.results.isNotEmpty()) {
            item { SlotBars(scan.results, best, plan?.activeSlot, Modifier.widthIn(max = SurveyContentMaxWidth)) }
            item { SpreadNote(scan.results, Modifier.widthIn(max = SurveyContentMaxWidth)) }
        }
        if (!scan.running && best != null && best.slot != plan?.activeSlot) {
            item {
                Button(
                    onClick = { confirmSlot = best.slot },
                    modifier = Modifier.widthIn(max = SurveyContentMaxWidth).fillMaxWidth(),
                ) {
                    Text(stringResource(Res.string.site_survey_use_slot, best.slot))
                }
            }
        }
    }
    confirmSlot?.let { slot ->
        AlertDialog(
            onDismissRequest = { confirmSlot = null },
            title = { Text(stringResource(Res.string.site_survey_use_slot_title, slot)) },
            text = { Text(stringResource(Res.string.site_survey_use_slot_body, slot)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmSlot = null
                        onUseSlot(slot)
                    },
                ) {
                    Text(stringResource(Res.string.site_survey_use_slot, slot))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmSlot = null }) { Text(stringResource(Res.string.cancel)) }
            },
        )
    }
}

@Composable
private fun ScanIntro(
    scan: SiteSurveyScanState,
    plan: SurveyRadioPlan?,
    onStart: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SurveyCard(modifier) {
        if (plan != null && !plan.scannable) {
            Text(stringResource(Res.string.site_survey_scan_not_scannable), style = MaterialTheme.typography.bodyMedium)
            return@SurveyCard
        }
        Text(
            stringResource(Res.string.site_survey_scan_intro, plan?.totalSlots ?: 0),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (scan.running) {
            val done = scan.results.size
            LinearProgressIndicator(
                progress = { done / scan.totalSlots.coerceAtLeast(1).toFloat() },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                stringResource(Res.string.site_survey_scan_progress, scan.slot ?: done, scan.totalSlots),
                style = MaterialTheme.typography.labelLarge,
            )
            OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(Res.string.site_survey_scan_stop))
            }
        } else {
            Button(onClick = onStart, enabled = plan != null, modifier = Modifier.fillMaxWidth()) {
                Text(
                    stringResource(
                        if (scan.results.isEmpty()) {
                            Res.string.site_survey_scan_start
                        } else {
                            Res.string.site_survey_scan_again
                        },
                    ),
                )
            }
        }
    }
}

@Composable
private fun ScanErrorText(error: ScanError, modifier: Modifier = Modifier) {
    val text =
        when (error) {
            ScanError.NOT_SCANNABLE -> Res.string.site_survey_scan_not_scannable
            ScanError.RECONNECT_TIMEOUT -> Res.string.site_survey_scan_error_reconnect
            ScanError.CANCELLED -> Res.string.site_survey_scan_error_cancelled
            ScanError.FAILED -> Res.string.site_survey_scan_error_failed
        }
    Text(
        stringResource(text),
        style = MaterialTheme.typography.bodyMedium,
        color = if (error == ScanError.CANCELLED) MaterialTheme.colorScheme.onSurfaceVariant else SurveyColors.Poor,
        modifier = modifier.fillMaxWidth(),
    )
}

private fun slotColor(noise: Int?, quietest: Int?): Color = when {
    noise == null || quietest == null -> Color.Gray
    noise - quietest <= CLEAN_WITHIN_DB -> SurveyColors.Good
    noise - quietest <= MARGINAL_WITHIN_DB -> SurveyColors.Marginal
    else -> SurveyColors.Poor
}

@Composable
private fun SlotBars(results: List<SlotNoise>, best: SlotNoise?, activeSlot: Int?, modifier: Modifier = Modifier) {
    val quietest = best?.noiseFloor
    SurveyCard(modifier) {
        Text(stringResource(Res.string.site_survey_scan_chart_title), style = MaterialTheme.typography.titleSmall)
        results.forEach { slot ->
            SlotRow(
                slot = slot,
                fraction =
                slot.noiseFloor
                    ?.let { n -> quietest?.let { q -> (1f + (n - q)) / BAR_SPAN_DB } }
                    ?.coerceIn(MIN_BAR_FRACTION, 1f) ?: 0f,
                color = slotColor(slot.noiseFloor, quietest),
                tag =
                when (slot.slot) {
                    best?.slot -> stringResource(Res.string.site_survey_slot_best)
                    activeSlot -> stringResource(Res.string.site_survey_slot_current)
                    else -> null
                },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                stringResource(Res.string.site_survey_legend_clean),
                color = SurveyColors.Good,
                style = MaterialTheme.typography.labelMedium,
            )
            Text(
                stringResource(Res.string.site_survey_legend_marginal),
                color = SurveyColors.Marginal,
                style = MaterialTheme.typography.labelMedium,
            )
            Text(
                stringResource(Res.string.site_survey_legend_noisy),
                color = SurveyColors.Poor,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun SlotRow(slot: SlotNoise, fraction: Float, color: Color, tag: String?) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            NumberFormatter.format(slot.frequencyMhz, FREQUENCY_DECIMALS),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.width(FrequencyWidth),
        )
        Box(
            Modifier.weight(1f)
                .height(BarHeight)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp)),
        ) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(color, RoundedCornerShape(6.dp)))
        }
        Text(
            slot.noiseFloor?.toString() ?: "–",
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.End,
            modifier = Modifier.width(36.dp),
        )
        Text(
            tag.orEmpty(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.width(48.dp),
        )
    }
}

@Composable
private fun SpreadNote(results: List<SlotNoise>, modifier: Modifier = Modifier) {
    val floors = results.mapNotNull { it.noiseFloor }
    if (floors.size < 2) return
    val spread = floors.max() - floors.min()
    if (spread < NOTABLE_SPREAD_DB) return
    Text(
        stringResource(Res.string.site_survey_scan_spread, spread),
        style = MaterialTheme.typography.bodyMedium,
        modifier = modifier.fillMaxWidth(),
    )
}

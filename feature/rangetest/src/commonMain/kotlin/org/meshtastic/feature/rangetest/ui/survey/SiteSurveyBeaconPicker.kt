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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.common.util.NumberFormatter
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.range_test_clear_search
import org.meshtastic.core.resources.range_test_search_nodes
import org.meshtastic.core.resources.site_survey_link_direct
import org.meshtastic.core.resources.site_survey_link_mqtt
import org.meshtastic.core.resources.site_survey_link_relayed
import org.meshtastic.core.resources.site_survey_no_direct_nodes
import org.meshtastic.core.resources.site_survey_no_match
import org.meshtastic.core.resources.site_survey_no_nodes
import org.meshtastic.core.resources.site_survey_pick_beacon_body
import org.meshtastic.core.resources.site_survey_pick_beacon_title
import org.meshtastic.core.resources.site_survey_row_rssi
import org.meshtastic.core.resources.site_survey_row_snr
import org.meshtastic.core.resources.site_survey_sends_beacons
import org.meshtastic.core.resources.site_survey_show_indirect
import org.meshtastic.core.ui.icon.Close
import org.meshtastic.core.ui.icon.Favorite
import org.meshtastic.core.ui.icon.MeshtasticIcons
import org.meshtastic.core.ui.icon.Search
import org.meshtastic.core.ui.util.formatAgo
import org.meshtastic.feature.rangetest.survey.BeaconCandidate
import org.meshtastic.feature.rangetest.survey.BeaconLink
import org.meshtastic.feature.rangetest.survey.BeaconPickerList

private const val DIMMED_ALPHA = 0.5f

/**
 * Picks the survey beacon out of a node list that can run to hundreds: a search field, and by default only the nodes
 * our radio hears directly, since a relayed or MQTT node has no signal to measure here. The best candidates come first
 * (Range Test senders, favourites, then most recently heard).
 */
@Composable
internal fun BeaconPicker(
    picker: BeaconPickerList,
    query: String,
    showAll: Boolean,
    onQueryChange: (String) -> Unit,
    onShowAllChange: (Boolean) -> Unit,
    onPick: (BeaconCandidate) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        PickerHeader(
            query = query,
            showAll = showAll,
            hidden = picker.hiddenMatches,
            onQueryChange = onQueryChange,
            onShowAllChange = onShowAllChange,
            modifier = Modifier.widthIn(max = SurveyContentMaxWidth).padding(horizontal = 16.dp, vertical = 12.dp),
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (picker.rows.isEmpty()) {
                item { EmptyPicker(query, picker.hiddenMatches, Modifier.widthIn(max = SurveyContentMaxWidth)) }
            }
            items(picker.rows, key = { it.num }) { candidate ->
                CandidateRow(
                    candidate = candidate,
                    onPick = { onPick(candidate) },
                    modifier = Modifier.widthIn(max = SurveyContentMaxWidth).fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun PickerHeader(
    query: String,
    showAll: Boolean,
    hidden: Int,
    onQueryChange: (String) -> Unit,
    onShowAllChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(Res.string.site_survey_pick_beacon_title), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(Res.string.site_survey_pick_beacon_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text(stringResource(Res.string.range_test_search_nodes)) },
            leadingIcon = { Icon(MeshtasticIcons.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(MeshtasticIcons.Close, stringResource(Res.string.range_test_clear_search))
                    }
                }
            },
        )
        // Shown while it hides something, and while it is on so it can be turned off again.
        if (hidden > 0 || showAll) {
            FilterChip(
                selected = showAll,
                onClick = { onShowAllChange(!showAll) },
                label = { Text(stringResource(Res.string.site_survey_show_indirect, hidden)) },
            )
        }
    }
}

@Composable
private fun EmptyPicker(query: String, hidden: Int, modifier: Modifier = Modifier) {
    val text =
        when {
            query.isNotBlank() && hidden == 0 -> stringResource(Res.string.site_survey_no_match, query.trim())
            hidden > 0 -> stringResource(Res.string.site_survey_no_direct_nodes)
            else -> stringResource(Res.string.site_survey_no_nodes)
        }
    Text(text, style = MaterialTheme.typography.bodyMedium, modifier = modifier.padding(vertical = 24.dp))
}

/**
 * One node: name, id, how it reaches us, its last signal and when it was heard. A node that cannot measure this spot
 * (relayed or MQTT, shown only on request) is dimmed and cannot be picked.
 */
@Composable
private fun CandidateRow(candidate: BeaconCandidate, onPick: () -> Unit, modifier: Modifier = Modifier) {
    val rowModifier = if (candidate.usable) Modifier.clickable(onClick = onPick) else Modifier.alpha(DIMMED_ALPHA)
    Column(modifier.then(rowModifier)) {
        Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (candidate.isFavorite) {
                    Icon(
                        MeshtasticIcons.Favorite,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    candidate.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (candidate.sendsBeacons) {
                    Text(
                        stringResource(Res.string.site_survey_sends_beacons),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Text(
                candidateDetails(candidate),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        HorizontalDivider()
    }
}

/** "!a1b2c3d4 · Direct · SNR 6.5 dB · -97 dBm · 2m ago": the facts that decide whether a node makes a good beacon. */
@Composable
private fun candidateDetails(candidate: BeaconCandidate): String {
    val link =
        when (candidate.link) {
            BeaconLink.DIRECT -> stringResource(Res.string.site_survey_link_direct)
            BeaconLink.RELAYED -> stringResource(Res.string.site_survey_link_relayed)
            BeaconLink.MQTT -> stringResource(Res.string.site_survey_link_mqtt)
        }
    val parts = mutableListOf(candidate.id, link)
    // A relayed or MQTT node's stored signal is the relay's or none: only a direct one's is worth showing.
    if (candidate.usable) {
        candidate.snr?.let { parts += stringResource(Res.string.site_survey_row_snr, NumberFormatter.format(it, 1)) }
        candidate.rssi?.let { parts += stringResource(Res.string.site_survey_row_rssi, it) }
    }
    if (candidate.lastHeardSec > 0) parts += formatAgo(candidate.lastHeardSec)
    return parts.joinToString(" · ")
}

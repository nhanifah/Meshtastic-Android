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
package org.meshtastic.feature.map.tracker

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.meshtastic.core.common.util.NumberFormatter
import org.meshtastic.core.model.Node
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.close
import org.meshtastic.core.resources.live_update_hops
import org.meshtastic.core.resources.tracker_point_direct
import org.meshtastic.core.resources.tracker_point_mqtt
import org.meshtastic.core.resources.tracker_point_only_our_radio
import org.meshtastic.core.resources.tracker_point_own
import org.meshtastic.core.resources.tracker_point_relay_unknown
import org.meshtastic.core.resources.tracker_point_relayed
import org.meshtastic.core.resources.tracker_point_relayed_guess
import org.meshtastic.core.resources.tracker_point_signal
import org.meshtastic.core.resources.tracker_point_this_radio
import org.meshtastic.core.resources.tracker_point_unknown_route
import org.meshtastic.core.ui.icon.Close
import org.meshtastic.core.ui.icon.MeshtasticIcons
import org.meshtastic.core.ui.util.formatAgo

/**
 * What a tapped trail dot tells about its fix, as aprs.to's station popup does: when it was sent, and how it reached
 * this radio, by which relay, in how many hops and at what signal. The map draws [path]'s line alongside.
 */
@Composable
fun TrailPointCard(
    selection: TrailPointSelection,
    onOpenNode: (Int) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val selected = selection.selected
    val sender = selection.sender
    Card(modifier = modifier.widthIn(max = CARD_MAX_WIDTH.dp)) {
        Column(
            modifier = Modifier.padding(start = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f).clickable { onOpenNode(selected.nodeNum) }.padding(top = 12.dp)) {
                    Text(
                        text = sender.label(selected.nodeNum),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = formatAgo(selected.point.timeSeconds.toInt()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(MeshtasticIcons.Close, contentDescription = stringResource(Res.string.close))
                }
            }
            ReceptionLines(selection.path, selection.ourNode)
        }
    }
}

/** The card for the trail dot the tracker has selected, if any; shared by every map engine. */
@Composable
fun TrailPointCardSlot(onOpenNode: (Int) -> Unit, modifier: Modifier = Modifier) {
    val tracker: TrackerViewModel = koinViewModel()
    val selection by tracker.selectedPoint.collectAsStateWithLifecycle()
    val current = selection ?: return
    TrailPointCard(
        selection = current,
        onOpenNode = onOpenNode,
        onClose = { tracker.selectPoint(null) },
        modifier = modifier,
    )
}

@Composable
private fun ReceptionLines(path: ReceptionPath, ourNode: Node?) =
    Column(modifier = Modifier.padding(end = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val us =
            ourNode?.user?.long_name?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.tracker_point_this_radio)
        val route = path.route
        Text(text = route.describe(us), style = MaterialTheme.typography.bodyMedium)
        val reception = path.reception
        val heard = route is ReceptionRoute.Direct || route is ReceptionRoute.Relayed
        if (heard && reception != null) {
            reception.hopsAway?.let {
                Text(stringResource(Res.string.live_update_hops, it), style = MaterialTheme.typography.bodyMedium)
            }
            val snr = reception.snr
            val rssi = reception.rssi
            if (snr != null && rssi != null) {
                Text(
                    stringResource(Res.string.tracker_point_signal, NumberFormatter.format(snr, 1), rssi),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(
                text = stringResource(Res.string.tracker_point_only_our_radio),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

@Composable
private fun ReceptionRoute.describe(us: String): String = when (this) {
    ReceptionRoute.Own -> stringResource(Res.string.tracker_point_own)

    ReceptionRoute.Mqtt -> stringResource(Res.string.tracker_point_mqtt)

    ReceptionRoute.Unknown -> stringResource(Res.string.tracker_point_unknown_route)

    ReceptionRoute.Direct -> stringResource(Res.string.tracker_point_direct, us)

    is ReceptionRoute.Relayed -> {
        val relayNode = relay
        when {
            relayNode == null -> stringResource(Res.string.tracker_point_relay_unknown, relayByte.toHexByte())
            certain -> stringResource(Res.string.tracker_point_relayed, relayNode.label(relayNode.num), us)
            else -> stringResource(Res.string.tracker_point_relayed_guess, relayNode.label(relayNode.num), us)
        }
    }
}

/** A node's long name, else its id, else its number as an id. */
private fun Node?.label(nodeNum: Int): String = this?.user?.long_name?.takeIf { it.isNotBlank() }
    ?: this?.user?.id?.takeIf { it.isNotBlank() }
    ?: "!" + nodeNum.toUInt().toString(HEX).padStart(NODE_ID_DIGITS, '0')

private fun Int.toHexByte(): String = toString(HEX).padStart(2, '0')

private const val HEX = 16
private const val NODE_ID_DIGITS = 8
private const val CARD_MAX_WIDTH = 360

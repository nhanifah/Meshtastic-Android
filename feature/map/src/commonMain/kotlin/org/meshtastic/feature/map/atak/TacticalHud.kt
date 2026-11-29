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
package org.meshtastic.feature.map.atak

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.common.util.NumberFormatter
import org.meshtastic.core.common.util.bearing
import org.meshtastic.core.common.util.latLongToMeter
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.atak_hud_center
import org.meshtastic.core.resources.atak_hud_clear_reference
import org.meshtastic.core.resources.atak_hud_range_bearing
import org.meshtastic.core.resources.atak_hud_reference
import org.meshtastic.core.resources.atak_hud_self
import org.meshtastic.core.resources.atak_hud_set_reference

/**
 * ATAK's tactical readouts over a map: a crosshair at the centre, the centre's MGRS grid reference, our own, and the
 * range and bearing to the crosshair. Pure overlay, so both map engines draw the same thing.
 *
 * Range and bearing are from us, or from a reference point once one is set: pan the crosshair onto a spot, set it as
 * the reference, then pan onto another to measure between the two.
 */
@Composable
fun TacticalHud(center: HudPoint?, self: HudPoint?, modifier: Modifier = Modifier) {
    var reference by rememberSaveable(stateSaver = HudPoint.Saver) { mutableStateOf<HudPoint?>(null) }
    Box(modifier = modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.align(Alignment.Center).size(CROSSHAIR_SIZE)) {
            val c = Offset(size.width / 2, size.height / 2)
            val arm = size.width / 2
            val gap = arm * CROSSHAIR_GAP_FRACTION
            val stroke = 2.dp.toPx()
            listOf(Offset(1f, 0f), Offset(-1f, 0f), Offset(0f, 1f), Offset(0f, -1f)).forEach { d ->
                drawLine(HUD_SHADOW, c + d * gap, c + d * arm, strokeWidth = stroke * 2)
                drawLine(HUD_GREEN, c + d * gap, c + d * arm, strokeWidth = stroke)
            }
        }
        Column(
            modifier =
            Modifier.align(Alignment.BottomStart)
                .padding(start = 12.dp, bottom = 96.dp)
                .background(HUD_PANEL, RoundedCornerShape(6.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            center?.let { Readout(stringResource(Res.string.atak_hud_center), Mgrs.format(it.latitude, it.longitude)) }
            self?.let { Readout(stringResource(Res.string.atak_hud_self), Mgrs.format(it.latitude, it.longitude)) }
            reference?.let {
                Readout(stringResource(Res.string.atak_hud_reference), Mgrs.format(it.latitude, it.longitude))
            }
            val from = reference ?: self
            if (center != null && from != null) {
                val meters = latLongToMeter(from.latitude, from.longitude, center.latitude, center.longitude)
                val degrees = bearing(from.latitude, from.longitude, center.latitude, center.longitude)
                Text(
                    text =
                    stringResource(Res.string.atak_hud_range_bearing, formatRange(meters), formatBearing(degrees)),
                    style = HUD_TEXT,
                )
            }
            Row(modifier = Modifier.padding(top = 4.dp)) {
                HudButton(stringResource(Res.string.atak_hud_set_reference), enabled = center != null) {
                    reference = center
                }
                if (reference != null) {
                    Spacer(Modifier.width(12.dp))
                    HudButton(stringResource(Res.string.atak_hud_clear_reference), enabled = true) { reference = null }
                }
            }
        }
    }
}

@Composable
private fun HudButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Text(
        text = "[$label]",
        style = HUD_TEXT.copy(color = if (enabled) HUD_GREEN else HUD_DIM),
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick).padding(vertical = 6.dp),
    )
}

@Composable
private fun Readout(label: String, mgrs: String?) {
    Text(text = "$label  ${mgrs ?: "—"}", style = HUD_TEXT)
}

/** Metres under a kilometre, then kilometres to one decimal, as ATAK's range readout does. */
fun formatRange(meters: Double): String = if (meters < METERS_PER_KM) {
    "${NumberFormatter.format(meters, 0)} m"
} else {
    "${NumberFormatter.format(meters / METERS_PER_KM, 1)} km"
}

/** Whole degrees, 000 to 359, zero-padded the way a compass bearing is read out. */
fun formatBearing(degrees: Double): String {
    val whole = ((degrees % FULL_TURN + FULL_TURN) % FULL_TURN).toInt() % FULL_TURN.toInt()
    return whole.toString().padStart(BEARING_DIGITS, '0')
}

private const val METERS_PER_KM = 1_000.0
private const val FULL_TURN = 360.0
private const val BEARING_DIGITS = 3
private const val CROSSHAIR_GAP_FRACTION = 0.3f
private val CROSSHAIR_SIZE = 48.dp
private val HUD_GREEN = Color(0xFF00FF66)
private val HUD_DIM = Color(0xFF2E7D4F)
private val HUD_SHADOW = Color(0x99000000)
private val HUD_PANEL = Color(0xB3000000)
private val HUD_TEXT =
    TextStyle(color = HUD_GREEN, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 13.sp)

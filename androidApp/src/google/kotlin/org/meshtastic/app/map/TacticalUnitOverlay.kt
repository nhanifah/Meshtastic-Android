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
package org.meshtastic.app.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MapStyleOptions
import com.google.maps.android.compose.Marker
import com.google.maps.android.compose.rememberUpdatedMarkerState
import org.meshtastic.core.takserver.TacticalUnit
import org.meshtastic.feature.map.atak.TacticalSymbols
import org.meshtastic.feature.map.atak.UnitIcon
import kotlin.math.ceil

/** Above node chips, so a unit is never hidden under a chip. */
private const val UNIT_Z_INDEX = 6f

/** The most units drawn, so a busy TAK channel cannot add markers without bound. */
private const val MAX_UNITS = 64

/**
 * ATAK mode's TAK units on the Google map: each one's team-coloured dot, role code and callsign, centred on its
 * position. Tapping a unit opens the node that sent it.
 */
@Composable
internal fun TacticalUnitOverlay(units: List<TacticalUnit>, onUnitClick: (Int) -> Unit) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    units.take(MAX_UNITS).forEach { unit ->
        key(unit.uid) {
            val icon =
                remember(unit.callsign, unit.team, unit.role, density) {
                    TacticalSymbols.unitIcon(unit, measurer, density).toBitmapDescriptor(density)
                }
            Marker(
                state = rememberUpdatedMarkerState(position = LatLng(unit.latitude, unit.longitude)),
                icon = icon,
                anchor = Offset(CENTER, CENTER),
                zIndex = UNIT_Z_INDEX,
                onClick = {
                    onUnitClick(unit.senderNodeNum)
                    true
                },
            )
        }
    }
}

private const val CENTER = 0.5f

private fun UnitIcon.toBitmapDescriptor(density: Density): BitmapDescriptor {
    val bitmap = ImageBitmap(ceil(width).toInt().coerceAtLeast(1), ceil(height).toInt().coerceAtLeast(1))
    CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(bitmap), Size(width, height)) { draw() }
    return BitmapDescriptorFactory.fromBitmap(bitmap.asAndroidBitmap())
}

/**
 * ATAK's dark basemap for the tactical view. Set as a style rather than through the map colour scheme, which the
 * classic (non-cloud) Google map does not apply.
 */
internal val TACTICAL_MAP_STYLE: MapStyleOptions by lazy {
    MapStyleOptions(
        """
        [
          {"elementType":"geometry","stylers":[{"color":"#1d2329"}]},
          {"elementType":"labels.text.fill","stylers":[{"color":"#8a9aa8"}]},
          {"elementType":"labels.text.stroke","stylers":[{"color":"#11161b"}]},
          {"featureType":"administrative","elementType":"geometry","stylers":[{"color":"#3c4650"}]},
          {"featureType":"poi","stylers":[{"visibility":"off"}]},
          {"featureType":"road","elementType":"geometry","stylers":[{"color":"#353f49"}]},
          {"featureType":"road","elementType":"geometry.stroke","stylers":[{"color":"#1b2127"}]},
          {"featureType":"road.highway","elementType":"geometry","stylers":[{"color":"#4a5560"}]},
          {"featureType":"transit","stylers":[{"visibility":"off"}]},
          {"featureType":"water","elementType":"geometry","stylers":[{"color":"#0c1a26"}]},
          {"featureType":"landscape.natural","elementType":"geometry","stylers":[{"color":"#20292f"}]}
        ]
        """
            .trimIndent(),
    )
}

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
package org.meshtastic.feature.map.maplibre.layers

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.DpSize
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import org.meshtastic.core.takserver.TacticalUnit
import org.meshtastic.feature.map.atak.TacticalSymbols
import org.meshtastic.feature.map.atak.UnitIcon
import org.meshtastic.feature.map.maplibre.geojson.rememberFeatureSource

private const val UID_KEY = "uid"

/** The most units drawn, so a busy TAK channel cannot add layers without bound. */
private const val MAX_UNITS = 64

/**
 * ATAK mode's TAK units: each one's team-coloured dot, role code and callsign. Tapping a unit opens the node that sent
 * it. MapLibre binds one image per layer, so each unit is its own layer over a shared source.
 */
@Composable
internal fun TacticalUnitLayers(units: List<TacticalUnit>, onUnitClick: (Int) -> Unit) {
    val shown = remember(units) { units.take(MAX_UNITS) }
    val source = rememberFeatureSource(shown) { unitFeatures(shown) }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current

    shown.forEachIndexed { index, unit ->
        val icon =
            remember(unit.callsign, unit.team, unit.role, density) {
                TacticalSymbols.unitIcon(unit, measurer, density)
            }
        val painter = remember(icon) { icon.toPainter() }
        val size = with(density) { DpSize(icon.width.toDp(), icon.height.toDp()) }
        SymbolLayer(
            id = "tak-unit-$index",
            source = source,
            filter = feature[UID_KEY].asString() eq const(unit.uid),
            iconImage = image(painter, size),
            iconAllowOverlap = const(true),
            onClick = {
                onUnitClick(unit.senderNodeNum)
                ClickResult.Consume
            },
        )
    }
}

private fun unitFeatures(units: List<TacticalUnit>): FeatureCollection<Point, JsonObject?> = FeatureCollection(
    units.map { unit ->
        Feature<Point, JsonObject?>(
            geometry = Point(Position(longitude = unit.longitude, latitude = unit.latitude)),
            properties = buildJsonObject { put(UID_KEY, unit.uid) },
        )
    },
)

private fun UnitIcon.toPainter(): Painter = object : Painter() {
    override val intrinsicSize: Size = Size(width, height)

    override fun DrawScope.onDraw() {
        draw()
    }
}

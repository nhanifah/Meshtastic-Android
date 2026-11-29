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
@file:Suppress("MagicNumber")

package org.meshtastic.feature.map.maplibre

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.convertToColor
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Point
import org.meshtastic.core.ui.util.RangeTestMapPoint
import org.meshtastic.core.ui.util.RangeTestPointClass
import org.meshtastic.feature.map.maplibre.geojson.rememberFeatureSource
import org.meshtastic.feature.map.maplibre.geojson.toCssHex
import org.maplibre.spatialk.geojson.Position as GeoPosition

private const val POINT_COLOR_KEY = "color"
private val RelayedRing = Color(0xFF212121)
private val UnknownRing = Color(0xFFFFFFFF)

/** Symbol of one point class: radius, ring colour (null = the point's own colour), ring width, filled or hollow. */
private data class PointStyle(val radius: Dp, val ring: Color?, val ringWidth: Dp, val filled: Boolean)

private fun styleOf(pointClass: RangeTestPointClass): PointStyle = when (pointClass) {
    RangeTestPointClass.DIRECT -> PointStyle(radius = 5.dp, ring = Color.White, ringWidth = 1.dp, filled = true)

    RangeTestPointClass.RELAYED -> PointStyle(radius = 4.dp, ring = RelayedRing, ringWidth = 3.dp, filled = true)

    RangeTestPointClass.UNKNOWN_HOPS ->
        PointStyle(radius = 4.dp, ring = UnknownRing, ringWidth = 3.dp, filled = true)

    RangeTestPointClass.MISSED -> PointStyle(radius = 5.dp, ring = null, ringWidth = 2.5.dp, filled = false)
}

/** Drawing order: missed rings first, so a reception at the same spot stays visible on top. */
private val DRAW_ORDER =
    listOf(
        RangeTestPointClass.MISSED,
        RangeTestPointClass.UNKNOWN_HOPS,
        RangeTestPointClass.RELAYED,
        RangeTestPointClass.DIRECT,
    )

/**
 * The measurement points, one circle layer per [RangeTestPointClass] so each class keeps its own symbol: filled dots
 * for received beacons (ringed when relayed or of unknown hop count) and hollow rings for missed ones.
 */
@Composable
internal fun RangeTestPointLayers(points: List<RangeTestMapPoint>) {
    if (points.isEmpty()) return
    val byClass = remember(points) { points.groupBy { it.pointClass } }
    DRAW_ORDER.forEach { pointClass ->
        val classPoints = byClass[pointClass].orEmpty()
        if (classPoints.isNotEmpty()) PointClassLayer(pointClass, classPoints)
    }
}

@Composable
private fun PointClassLayer(pointClass: RangeTestPointClass, points: List<RangeTestMapPoint>) {
    val style = styleOf(pointClass)
    val source =
        rememberFeatureSource(points) {
            FeatureCollection(
                points.map { p ->
                    Feature<Point, JsonObject?>(
                        geometry = Point(GeoPosition(longitude = p.longitude, latitude = p.latitude)),
                        properties = buildJsonObject { put(POINT_COLOR_KEY, p.argb.toCssHex()) },
                    )
                },
            )
        }
    val own = feature[POINT_COLOR_KEY].convertToColor(const(Color.Gray))
    CircleLayer(
        id = "rangetest-points-${pointClass.name.lowercase()}",
        source = source,
        color = if (style.filled) own else const(Color.Transparent),
        radius = const(style.radius),
        strokeColor = style.ring?.let { const(it) } ?: own,
        strokeWidth = const(style.ringWidth),
    )
}

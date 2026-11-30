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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.maplibre.compose.expressions.dsl.asNumber
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.convertToColor
import org.maplibre.compose.expressions.dsl.dp
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.LineString
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import org.meshtastic.core.common.util.nowMillis
import org.meshtastic.core.common.util.nowSeconds
import org.meshtastic.core.repository.TrackerSettings
import org.meshtastic.feature.map.maplibre.geojson.rememberFeatureSource
import org.meshtastic.feature.map.maplibre.geojson.toCssHex
import org.meshtastic.feature.map.tracker.NodeTrail
import org.meshtastic.feature.map.tracker.SelectedTrailPoint
import org.meshtastic.feature.map.tracker.TrackerRipple
import org.meshtastic.feature.map.tracker.TrackerZoom
import org.meshtastic.feature.map.tracker.TrailPoint
import org.meshtastic.feature.map.tracker.TrailPointSelection
import org.meshtastic.feature.map.tracker.deadReckoningEnd

private const val COLOR_KEY = "color"
private const val ALPHA_KEY = "alpha"
private const val RADIUS_KEY = "radius"
private const val NODE_KEY = "node"
private const val INDEX_KEY = "index"

/**
 * The tracker's trails on the mesh map, drawn the way aprs.to draws a station:
 * - a solid line where the node travelled (weight 4, 70% opacity, no fade with age);
 * - a dashed `6,8` line where it jumped;
 * - a dot on every earlier fix, from zoom 11;
 * - a dashed `2,8` dead-reckoning line ahead of a moving node, redrawn every second as it grows;
 * - three rings rippling out for a second when a fix is heard.
 *
 * Trails show from zoom 9 (10 past an 18-hour tail), in MapLibre's zoom, which is one lower for the same scale.
 * Declared before the node layers so the chips stay on top and every tap still reaches them.
 *
 * @param trailColors Node number to the trail's colour, as packed ARGB.
 */
@Composable
internal fun TrackerLayers(
    trails: List<NodeTrail>,
    trailColors: Map<Int, Int>,
    settings: TrackerSettings,
    selection: TrailPointSelection?,
    onPointClick: (SelectedTrailPoint) -> Unit,
) {
    val trailsMinZoom = TrackerZoom.trails(settings.tailMinutes) - TrackerZoom.MAPLIBRE_ZOOM_OFFSET
    val dotsMinZoom = TrackerZoom.DOTS - TrackerZoom.MAPLIBRE_ZOOM_OFFSET

    val lines = rememberFeatureSource(trails, trailColors) { segmentFeatures(trails, trailColors, jump = false) }
    LineLayer(
        id = "tracker-lines",
        source = lines,
        minZoom = trailsMinZoom,
        cap = const(LineCap.Round),
        join = const(LineJoin.Round),
        color = feature[COLOR_KEY].convertToColor(const(Color.Gray)),
        width = const(LINE_WIDTH_DP.dp),
        opacity = const(LINE_OPACITY),
    )

    if (settings.showJumps) {
        val jumps = rememberFeatureSource(trails, trailColors) { segmentFeatures(trails, trailColors, jump = true) }
        LineLayer(
            id = "tracker-jumps",
            source = jumps,
            minZoom = trailsMinZoom,
            cap = const(LineCap.Butt),
            color = feature[COLOR_KEY].convertToColor(const(Color.Gray)),
            width = const(JUMP_WIDTH_DP.dp),
            opacity = const(JUMP_OPACITY),
            // In line widths: aprs.to's 6 px on, 8 px off at weight 3.
            dasharray = const(listOf<Number>(JUMP_DASH, JUMP_GAP)),
        )
    }

    if (settings.showDirection && trails.any { it.motion != null }) {
        val now by rememberSecondTicker()
        val reckoning =
            rememberFeatureSource(trails, trailColors, now) { deadReckoningFeatures(trails, trailColors, now) }
        LineLayer(
            id = "tracker-dead-reckoning",
            source = reckoning,
            minZoom = trailsMinZoom,
            cap = const(LineCap.Butt),
            color = feature[COLOR_KEY].convertToColor(const(Color.Gray)),
            width = const(LINE_WIDTH_DP.dp),
            opacity = const(LINE_OPACITY),
            // In line widths: aprs.to's 2 px on, 8 px off at weight 4.
            dasharray = const(listOf<Number>(DR_DASH, DR_GAP)),
        )
    }

    if (settings.showDots) {
        val dots = rememberFeatureSource(trails, trailColors) { dotFeatures(trails, trailColors) }
        CircleLayer(
            id = "tracker-dots",
            source = dots,
            minZoom = dotsMinZoom,
            color = feature[COLOR_KEY].convertToColor(const(Color.Gray)),
            radius = const(DOT_RADIUS_DP.dp),
            strokeColor = const(Color.White),
            strokeWidth = const(DOT_STROKE_DP.dp),
            onClick = { features ->
                val tapped = features.firstNotNullOfOrNull { it.properties.toSelectedPoint(trails) }
                if (tapped == null) {
                    ClickResult.Pass
                } else {
                    onPointClick(tapped)
                    ClickResult.Consume
                }
            },
        )
    }

    if (selection != null) ReceptionPathLayers(selection, trailColors)

    TrackerRippleLayer(trails = trails, trailColors = trailColors, minZoom = trailsMinZoom)
}

/** The tapped dot's ring and the dashed line from it through the last relay to our radio, aprs.to's "heard by" line. */
@Composable
private fun ReceptionPathLayers(selection: TrailPointSelection, trailColors: Map<Int, Int>) {
    val color = Color(trailColors[selection.selected.nodeNum] ?: FALLBACK_COLOR)
    val line = selection.path.line
    if (line.size > 1) {
        val path =
            rememberFeatureSource(line) {
                FeatureCollection(
                    listOf(
                        Feature<LineString, JsonObject?>(
                            geometry = LineString(line.map { (lat, lon) -> Position(longitude = lon, latitude = lat) }),
                            properties = null,
                        ),
                    ),
                )
            }
        LineLayer(
            id = "tracker-reception-path",
            source = path,
            cap = const(LineCap.Butt),
            color = const(color),
            width = const(PATH_WIDTH_DP.dp),
            opacity = const(PATH_OPACITY),
            dasharray = const(listOf<Number>(PATH_DASH, PATH_GAP)),
        )
    }
    val point = selection.selected.point
    val ring =
        rememberFeatureSource(point) {
            FeatureCollection(listOf(Feature<Point, JsonObject?>(geometry = Point(point.toGeo()), properties = null)))
        }
    CircleLayer(
        id = "tracker-selected-dot",
        source = ring,
        color = const(color),
        radius = const(SELECTED_RADIUS_DP.dp),
        strokeColor = const(Color.White),
        strokeWidth = const(SELECTED_STROKE_DP.dp),
    )
}

/** The trail dot a tapped feature stands for, found by its node and its place on that node's trail. */
private fun JsonObject?.toSelectedPoint(trails: List<NodeTrail>): SelectedTrailPoint? {
    val nodeNum = this?.get(NODE_KEY)?.jsonPrimitive?.intOrNull
    val index = this?.get(INDEX_KEY)?.jsonPrimitive?.intOrNull
    val point = index?.let { i -> trails.firstOrNull { it.nodeNum == nodeNum }?.points?.getOrNull(i) }
    return if (nodeNum != null && point != null) SelectedTrailPoint(nodeNum, point) else null
}

/** aprs.to's "packet heard" ripple over each trail whose newest fix has just arrived. */
@Composable
private fun TrackerRippleLayer(trails: List<NodeTrail>, trailColors: Map<Int, Int>, minZoom: Float) {
    // Each new fix restarts the ripple for its node; a trail rebuilt by a trim keeps its time and does not.
    val fresh = remember(trails) { trails.filter { TrackerRipple.shouldRipple(it.lastReceivedSeconds, nowSeconds) } }
    var startedAt by remember { mutableLongStateOf(0L) }
    var elapsed by remember { mutableLongStateOf(TrackerRipple.TOTAL_MS) }
    LaunchedEffect(fresh) {
        if (fresh.isEmpty()) return@LaunchedEffect
        startedAt = nowMillis
        while (true) {
            elapsed = nowMillis - startedAt
            if (elapsed >= TrackerRipple.TOTAL_MS) break
            delay(RIPPLE_FRAME_MS)
        }
    }
    if (fresh.isEmpty() || elapsed >= TrackerRipple.TOTAL_MS) return
    val rings = rememberFeatureSource(fresh, trailColors, elapsed) { rippleFeatures(fresh, trailColors, elapsed) }
    CircleLayer(
        id = "tracker-ripple",
        source = rings,
        minZoom = minZoom,
        color = const(Color.Transparent),
        radius = feature[RADIUS_KEY].asNumber().dp,
        strokeColor = feature[COLOR_KEY].convertToColor(const(Color.Gray)),
        strokeWidth = const(RIPPLE_STROKE_DP.dp),
        strokeOpacity = feature[ALPHA_KEY].asNumber(),
    )
}

/** The current epoch second, ticking once a second while composed, for the growing dead-reckoning line. */
@Composable
private fun rememberSecondTicker() = remember {
    mutableStateOf(nowSeconds)
}
    .also { state ->
        LaunchedEffect(Unit) {
            while (true) {
                state.value = nowSeconds
                delay(SECOND_MS - nowMillis % SECOND_MS)
            }
        }
    }

internal fun segmentFeatures(
    trails: List<NodeTrail>,
    trailColors: Map<Int, Int>,
    jump: Boolean,
): FeatureCollection<LineString, JsonObject?> = FeatureCollection(
    trails.flatMap { trail ->
        val color = trail.colorHex(trailColors)
        trail.segments
            .filter { it.jump == jump && it.points.size > 1 }
            .map { segment ->
                Feature<LineString, JsonObject?>(
                    geometry = LineString(segment.points.map { it.toGeo() }),
                    properties = buildJsonObject { put(COLOR_KEY, color) },
                )
            }
    },
)

internal fun deadReckoningFeatures(
    trails: List<NodeTrail>,
    trailColors: Map<Int, Int>,
    nowSeconds: Long,
): FeatureCollection<LineString, JsonObject?> = FeatureCollection(
    trails.mapNotNull { trail ->
        val motion = trail.motion ?: return@mapNotNull null
        val (lat, lon) = deadReckoningEnd(motion, nowSeconds) ?: return@mapNotNull null
        Feature<LineString, JsonObject?>(
            geometry = LineString(listOf(motion.from.toGeo(), Position(longitude = lon, latitude = lat))),
            properties = buildJsonObject { put(COLOR_KEY, trail.colorHex(trailColors)) },
        )
    },
)

/**
 * Every fix but the newest, in the trail's colour at full strength: aprs.to does not fade a trail with age. The newest
 * is where the node's chip already sits, and a dot under it would only show as a ring around the chip.
 */
internal fun dotFeatures(trails: List<NodeTrail>, trailColors: Map<Int, Int>): FeatureCollection<Point, JsonObject?> =
    FeatureCollection(
        trails.flatMap { trail ->
            val color = trail.colorHex(trailColors)
            trail.points.dropLast(1).mapIndexed { index, point ->
                Feature<Point, JsonObject?>(
                    geometry = Point(point.toGeo()),
                    properties =
                    buildJsonObject {
                        put(COLOR_KEY, color)
                        put(NODE_KEY, trail.nodeNum)
                        put(INDEX_KEY, index)
                    },
                )
            }
        },
    )

internal fun rippleFeatures(
    trails: List<NodeTrail>,
    trailColors: Map<Int, Int>,
    elapsedMs: Long,
): FeatureCollection<Point, JsonObject?> = FeatureCollection(
    trails.flatMap { trail ->
        val color = trail.colorHex(trailColors)
        val at = trail.points.last().toGeo()
        (0 until TrackerRipple.RING_COUNT).mapNotNull { ring ->
            val alpha = TrackerRipple.ringAlpha(ring, elapsedMs)
            if (alpha <= 0f) return@mapNotNull null
            Feature<Point, JsonObject?>(
                geometry = Point(at),
                properties =
                buildJsonObject {
                    put(COLOR_KEY, color)
                    put(ALPHA_KEY, alpha)
                    put(RADIUS_KEY, RIPPLE_FIRST_RADIUS_DP + ring * RIPPLE_RADIUS_STEP_DP)
                },
            )
        }
    },
)

private fun NodeTrail.colorHex(trailColors: Map<Int, Int>): String = (trailColors[nodeNum] ?: FALLBACK_COLOR).toCssHex()

private fun TrailPoint.toGeo() = Position(longitude = longitude, latitude = latitude)

private const val LINE_WIDTH_DP = 4
private const val LINE_OPACITY = 0.7f
private const val JUMP_WIDTH_DP = 3
private const val JUMP_OPACITY = 0.6f
private const val JUMP_DASH = 2
private const val JUMP_GAP = 2.67
private const val DR_DASH = 0.5
private const val DR_GAP = 2
private const val DOT_RADIUS_DP = 5
private const val DOT_STROKE_DP = 1
private const val RIPPLE_FIRST_RADIUS_DP = 10
private const val RIPPLE_RADIUS_STEP_DP = 10
private const val RIPPLE_STROKE_DP = 3
private const val RIPPLE_FRAME_MS = 50L
private const val SECOND_MS = 1_000L
private const val PATH_WIDTH_DP = 3
private const val PATH_OPACITY = 0.9f
private const val PATH_DASH = 2
private const val PATH_GAP = 2
private const val SELECTED_RADIUS_DP = 8
private const val SELECTED_STROKE_DP = 3

/** Slate, for a trail whose node is not in the database any more. */
private const val FALLBACK_COLOR = 0xFF607D8B.toInt()

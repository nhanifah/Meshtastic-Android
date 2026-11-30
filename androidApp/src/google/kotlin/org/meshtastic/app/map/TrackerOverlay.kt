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

import android.graphics.Paint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.core.graphics.applyCanvas
import androidx.core.graphics.createBitmap
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.ButtCap
import com.google.android.gms.maps.model.Dash
import com.google.android.gms.maps.model.Gap
import com.google.android.gms.maps.model.JointType
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.PatternItem
import com.google.android.gms.maps.model.Polyline
import com.google.android.gms.maps.model.PolylineOptions
import com.google.android.gms.maps.model.RoundCap
import com.google.maps.android.compose.CameraPositionState
import com.google.maps.android.compose.InputHandler
import com.google.maps.android.compose.MapEffect
import com.google.maps.android.compose.MapsComposeExperimentalApi
import com.google.maps.android.compose.Polyline
import com.google.maps.android.compose.rememberUpdatedMarkerState
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.meshtastic.core.common.util.nowMillis
import org.meshtastic.core.common.util.nowSeconds
import org.meshtastic.core.repository.TrackerSettings
import org.meshtastic.feature.map.tracker.NodeTrail
import org.meshtastic.feature.map.tracker.SelectedTrailPoint
import org.meshtastic.feature.map.tracker.TrackerRipple
import org.meshtastic.feature.map.tracker.TrackerZoom
import org.meshtastic.feature.map.tracker.TrailPoint
import org.meshtastic.feature.map.tracker.TrailPointSelection
import org.meshtastic.feature.map.tracker.deadReckoningEnd
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.Color as ComposeColor
import com.google.maps.android.compose.Marker as ComposeMarker

/** What the overlay draws in one pass. */
private data class TrackerFrame(
    val trails: List<NodeTrail>,
    val trailColors: Map<Int, Int>,
    val settings: TrackerSettings,
)

/**
 * The tracker's trails on the Google map, drawn by the same rules as the MapLibre map's `TrackerLayers` and the same
 * look as aprs.to: solid where a node travelled, dashed where it jumped, a dot on every fix, a growing dead-reckoning
 * line ahead of a moving node, and a ripple when a fix is heard.
 *
 * The lines and dots are the map's own objects, added and updated here rather than through maps-compose nodes. A trail
 * is redrawn on every new fix while the cluster renderer and the pulsing node chips churn the same map, and drawing it
 * outside the composition keeps a trail on screen for as long as it exists, whatever else the map recomposes.
 *
 * @param trailColors Node number to the trail's colour, as packed ARGB.
 */
@OptIn(MapsComposeExperimentalApi::class)
@Composable
internal fun TrackerOverlay(
    trails: List<NodeTrail>,
    trailColors: Map<Int, Int>,
    settings: TrackerSettings,
    cameraPositionState: CameraPositionState,
    selection: TrailPointSelection?,
    onPointClick: (SelectedTrailPoint) -> Unit,
) {
    val density = LocalDensity.current.density
    val frame by rememberUpdatedState(TrackerFrame(trails, trailColors, settings))

    // The dots are the map's own markers, not maps-compose nodes, so their taps arrive here rather than at a Marker.
    InputHandler(
        onMarkerClick = { marker ->
            val tapped = marker.tag as? SelectedTrailPoint
            tapped?.let(onPointClick)
            tapped != null
        },
    )
    if (selection != null) ReceptionPathOverlay(selection, trailColors, density)

    MapEffect(density) { map ->
        val drawer = TrackerDrawer(map, density)
        try {
            coroutineScope {
                launch {
                    // Only crossing a zoom gate redraws, not every camera frame of a pinch.
                    snapshotFlow {
                        val zoom = cameraPositionState.position.zoom
                        val current = frame
                        val trailsShown = zoom >= TrackerZoom.trails(current.settings.tailMinutes)
                        Triple(current, trailsShown, trailsShown && zoom >= TrackerZoom.DOTS)
                    }
                        .distinctUntilChanged()
                        .collect { (current, trailsShown, dotsShown) ->
                            drawer.render(current, trailsShown, dotsShown, nowSeconds)
                        }
                }
                // The dead-reckoning line grows once a second, on the second, as aprs.to's does.
                launch {
                    while (true) {
                        delay(SECOND_MS - nowMillis % SECOND_MS)
                        drawer.updateDeadReckoning(nowSeconds)
                    }
                }
                launch {
                    snapshotFlow { frame.trails }
                        .distinctUntilChanged()
                        .collectLatest { current -> drawer.ripple(current) }
                }
                awaitCancellation()
            }
        } finally {
            drawer.clear()
        }
    }
}

/** Owns every map object the tracker has drawn, reusing them across passes so a redraw does not flicker. */
private class TrackerDrawer(private val map: GoogleMap, private val density: Float) {
    private val lines = mutableMapOf<Int, MutableList<Polyline>>()
    private val reckoning = mutableMapOf<Int, Polyline>()
    private val dots = mutableMapOf<Int, MutableList<Marker>>()
    private val dotIcons = mutableMapOf<Int, BitmapDescriptor>()
    private val ringIcons = mutableMapOf<Pair<Int, Int>, BitmapDescriptor>()
    private var last: TrackerFrame? = null
    private var trailsVisible = true
    private val lastRipple = mutableMapOf<Int, Long>()

    fun render(frame: TrackerFrame, trailsShown: Boolean, dotsShown: Boolean, now: Long) {
        last = frame
        trailsVisible = trailsShown
        val dotsVisible = dotsShown && frame.settings.showDots
        val present = frame.trails.mapTo(HashSet()) { it.nodeNum }
        (lines.keys - present).forEach { lines.remove(it)?.forEach(Polyline::remove) }
        (dots.keys - present).forEach { dots.remove(it)?.forEach(Marker::remove) }
        (reckoning.keys - present).forEach { reckoning.remove(it)?.remove() }

        frame.trails.forEach { trail ->
            val color = frame.trailColors[trail.nodeNum] ?: FALLBACK_COLOR
            val segments = trail.segments.filter { it.points.size > 1 && (!it.jump || frame.settings.showJumps) }
            val nodeLines = lines.getOrPut(trail.nodeNum) { mutableListOf() }
            segments.forEachIndexed { index, segment ->
                val line = nodeLines.getOrNull(index) ?: map.addPolyline(PolylineOptions()).also(nodeLines::add)
                line.points = segment.points.map { it.toLatLng() }
                if (segment.jump) line.styleJump(color) else line.styleTravel(color)
                line.isVisible = trailsVisible
            }
            while (nodeLines.size > segments.size) nodeLines.removeAt(nodeLines.lastIndex).remove()

            val nodeDots = dots.getOrPut(trail.nodeNum) { mutableListOf() }
            // The newest fix is under the node's chip already.
            val dotPoints =
                if (frame.settings.showDots) trail.points.dropLast(1).takeLast(MAX_DOTS_PER_TRAIL) else emptyList()
            val icon = dotIcons.getOrPut(color) { dotIcon(color, density) }
            dotPoints.forEachIndexed { index, point ->
                val dot = nodeDots.getOrNull(index) ?: addDot(icon).also(nodeDots::add)
                dot.position = point.toLatLng()
                dot.tag = SelectedTrailPoint(trail.nodeNum, point)
                dot.setIcon(icon)
                dot.isVisible = dotsVisible
            }
            while (nodeDots.size > dotPoints.size) nodeDots.removeAt(nodeDots.lastIndex).remove()
        }
        updateDeadReckoning(now)
    }

    fun updateDeadReckoning(now: Long) {
        val frame = last ?: return
        frame.trails.forEach { trail ->
            val motion = trail.motion
            val end = if (frame.settings.showDirection && motion != null) deadReckoningEnd(motion, now) else null
            if (motion == null || end == null) {
                reckoning.remove(trail.nodeNum)?.remove()
                return@forEach
            }
            val color = frame.trailColors[trail.nodeNum] ?: FALLBACK_COLOR
            val line =
                reckoning.getOrPut(trail.nodeNum) {
                    map.addPolyline(PolylineOptions()).also { it.styleReckoning(color) }
                }
            line.color = color.withAlpha(LINE_ALPHA)
            line.points = listOf(motion.from.toLatLng(), LatLng(end.first, end.second))
            line.isVisible = trailsVisible
        }
    }

    /** aprs.to's packet-heard ripple: three rings over each trail whose newest fix has just arrived. */
    suspend fun ripple(trails: List<NodeTrail>) {
        val now = nowSeconds
        val fresh = trails.filter {
            TrackerRipple.shouldRipple(it.lastReceivedSeconds, now) && lastRipple[it.nodeNum] != it.lastReceivedSeconds
        }
        fresh.forEach { lastRipple[it.nodeNum] = it.lastReceivedSeconds }
        if (fresh.isEmpty() || !trailsVisible) return
        val colors = last?.trailColors.orEmpty()
        val rings = fresh.flatMap { trail ->
            val color = colors[trail.nodeNum] ?: FALLBACK_COLOR
            (0 until TrackerRipple.RING_COUNT).map { ring ->
                val icon = ringIcons.getOrPut(color to ring) { ringIcon(color, ring, density) }
                ring to
                    map.addMarker(
                        MarkerOptions()
                            .position(trail.points.last().toLatLng())
                            .icon(icon)
                            .anchor(CENTER, CENTER)
                            .flat(true)
                            .alpha(0f)
                            .zIndex(RIPPLE_Z_INDEX),
                    )
            }
        }
        val start = nowMillis
        try {
            while (true) {
                val elapsed = nowMillis - start
                if (elapsed >= TrackerRipple.TOTAL_MS) break
                rings.forEach { (ring, marker) -> marker?.alpha = TrackerRipple.ringAlpha(ring, elapsed) }
                delay(RIPPLE_FRAME_MS)
            }
        } finally {
            rings.forEach { (_, marker) -> marker?.remove() }
        }
    }

    fun clear() {
        lines.values.flatten().forEach(Polyline::remove)
        dots.values.flatten().forEach(Marker::remove)
        reckoning.values.forEach(Polyline::remove)
        lines.clear()
        dots.clear()
        reckoning.clear()
    }

    private fun addDot(icon: BitmapDescriptor): Marker = checkNotNull(
        map.addMarker(
            MarkerOptions()
                .position(LatLng(0.0, 0.0))
                .icon(icon)
                .anchor(CENTER, CENTER)
                .flat(true)
                .zIndex(DOT_Z_INDEX),
        ),
    )

    private fun Polyline.styleTravel(color: Int) {
        this.color = color.withAlpha(LINE_ALPHA)
        width = LINE_WIDTH_DP * density
        pattern = null
        jointType = JointType.ROUND
        startCap = RoundCap()
        endCap = RoundCap()
        zIndex = TRAIL_Z_INDEX
    }

    private fun Polyline.styleJump(color: Int) {
        this.color = color.withAlpha(JUMP_ALPHA)
        width = JUMP_WIDTH_DP * density
        pattern = dashes(JUMP_DASH_DP, JUMP_GAP_DP)
        jointType = JointType.DEFAULT
        startCap = ButtCap()
        endCap = ButtCap()
        zIndex = TRAIL_Z_INDEX
    }

    private fun Polyline.styleReckoning(color: Int) {
        this.color = color.withAlpha(LINE_ALPHA)
        width = LINE_WIDTH_DP * density
        pattern = dashes(DR_DASH_DP, DR_GAP_DP)
        startCap = ButtCap()
        endCap = ButtCap()
        zIndex = RECKONING_Z_INDEX
    }

    private fun dashes(onDp: Float, offDp: Float): List<PatternItem> =
        listOf(Dash(onDp * density), Gap(offDp * density))
}

/** The tapped dot's ring and the dashed line from it through the last relay to our radio, aprs.to's "heard by" line. */
@Composable
private fun ReceptionPathOverlay(selection: TrailPointSelection, trailColors: Map<Int, Int>, density: Float) {
    val color = trailColors[selection.selected.nodeNum] ?: FALLBACK_COLOR
    val line = selection.path.line
    if (line.size > 1) {
        Polyline(
            points = line.map { (lat, lon) -> LatLng(lat, lon) },
            color = ComposeColor(color.withAlpha(PATH_ALPHA)),
            width = PATH_WIDTH_DP * density,
            pattern = listOf(Dash(PATH_DASH_DP * density), Gap(PATH_GAP_DP * density)),
            zIndex = PATH_Z_INDEX,
        )
    }
    val icon = remember(color, density) { dotIcon(color, density, SELECTED_SIZE_DP, SELECTED_RIM_DP) }
    ComposeMarker(
        state = rememberUpdatedMarkerState(position = selection.selected.point.toLatLng()),
        icon = icon,
        anchor = Offset(CENTER, CENTER),
        zIndex = PATH_Z_INDEX,
        onClick = { true },
    )
}

/** A filled dot with a white rim, drawn straight to a bitmap so building it never composes. */
private fun dotIcon(
    color: Int,
    density: Float,
    sizeDp: Float = DOT_SIZE_DP,
    rimDp: Float = DOT_RIM_DP,
): BitmapDescriptor {
    val sizePx = (sizeDp * density).roundToInt().coerceAtLeast(1)
    val bitmap = createBitmap(sizePx, sizePx)
    val radius = sizePx / 2f
    val rim = (rimDp * density).coerceAtLeast(1f)
    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    val stroke =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = rim
            this.color = android.graphics.Color.WHITE
        }
    bitmap.applyCanvas {
        drawCircle(radius, radius, radius - rim, fill)
        drawCircle(radius, radius, radius - rim / 2f, stroke)
    }
    return BitmapDescriptorFactory.fromBitmap(bitmap)
}

/** Ring [ring] of the ripple: an open circle, each one larger than the last. */
private fun ringIcon(color: Int, ring: Int, density: Float): BitmapDescriptor {
    val radiusDp = RIPPLE_FIRST_RADIUS_DP + ring * RIPPLE_RADIUS_STEP_DP
    val strokePx = RIPPLE_STROKE_DP * density
    val sizePx = ((radiusDp * 2) * density + strokePx * 2).roundToInt().coerceAtLeast(1)
    val bitmap = createBitmap(sizePx, sizePx)
    val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokePx
            this.color = color
        }
    bitmap.applyCanvas { drawCircle(sizePx / 2f, sizePx / 2f, radiusDp * density, paint) }
    return BitmapDescriptorFactory.fromBitmap(bitmap)
}

private fun Int.withAlpha(alpha: Float): Int =
    ((alpha * MAX_CHANNEL).roundToInt() shl ALPHA_SHIFT) or (this and RGB_MASK)

private fun TrailPoint.toLatLng() = LatLng(latitude, longitude)

/** Below the node chips and waypoints, above the basemap and imported layers. */
private const val TRAIL_Z_INDEX = 0.5f
private const val DOT_Z_INDEX = 0.7f
private const val RECKONING_Z_INDEX = 0.6f
private const val MAX_CHANNEL = 255
private const val ALPHA_SHIFT = 24
private const val RGB_MASK = 0x00FFFFFF
private const val RIPPLE_Z_INDEX = 0.8f
private const val LINE_ALPHA = 0.7f
private const val LINE_WIDTH_DP = 4f
private const val JUMP_ALPHA = 0.6f
private const val JUMP_WIDTH_DP = 3f
private const val JUMP_DASH_DP = 6f
private const val JUMP_GAP_DP = 8f
private const val DR_DASH_DP = 2f
private const val DR_GAP_DP = 8f
private const val DOT_SIZE_DP = 10f
private const val DOT_RIM_DP = 1f
private const val CENTER = 0.5f
private const val MAX_DOTS_PER_TRAIL = 200
private const val RIPPLE_FIRST_RADIUS_DP = 10f
private const val RIPPLE_RADIUS_STEP_DP = 10f
private const val RIPPLE_STROKE_DP = 3f
private const val RIPPLE_FRAME_MS = 50L
private const val SECOND_MS = 1_000L
private const val PATH_Z_INDEX = 0.9f
private const val PATH_ALPHA = 0.9f
private const val PATH_WIDTH_DP = 3f
private const val PATH_DASH_DP = 6f
private const val PATH_GAP_DP = 6f
private const val SELECTED_SIZE_DP = 18f
private const val SELECTED_RIM_DP = 3f

/** Slate, for a trail whose node is not in the database any more. */
private const val FALLBACK_COLOR = 0xFF607D8B.toInt()

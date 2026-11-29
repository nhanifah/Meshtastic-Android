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

// What aprs.to does over time and on screen, beyond the trail's own shape: the growing dead-reckoning line, the exact
// trim, its colours, its zoom gates and its "packet heard" ripple.

/**
 * Where [motion]'s dead-reckoning line ends at [nowSeconds]: as far along its heading as the node would have travelled
 * since the fix. Null once the fix is older than [TrackerRules.deadReckoningMaxSeconds], or while the line would still
 * be under a metre long.
 */
@Suppress("ReturnCount")
fun deadReckoningEnd(
    motion: TrailMotion,
    nowSeconds: Long,
    rules: TrackerRules = TrackerRules(),
): Pair<Double, Double>? {
    val elapsed = nowSeconds - motion.from.timeSeconds
    if (elapsed > rules.deadReckoningMaxSeconds) return null
    val distance = motion.speedMetersPerSecond * elapsed.coerceAtLeast(0L)
    if (distance < MIN_DEAD_RECKONING_METERS) return null
    return destinationPoint(motion.from.latitude, motion.from.longitude, motion.headingDeg, distance)
}

/**
 * The next moment (epoch seconds) after [nowSeconds] at which one of [fixTimes] falls out of a [tailSeconds] tail, so
 * the trail is trimmed exactly then, as aprs.to's per-fix timers do, rather than on a polling clock. Null when no fix
 * will leave the tail.
 */
fun nextTrimSeconds(fixTimes: Iterable<Long>, nowSeconds: Long, tailSeconds: Long): Long? =
    fixTimes.asSequence().map { it + tailSeconds + 1 }.filter { it > nowSeconds }.minOrNull()

private const val MIN_DEAD_RECKONING_METERS = 1.0

/**
 * aprs.to's trail colours: blue, purple, green and red. A station's colour is the sum of its callsign's characters
 * modulo four; here the node's id (`!a1b2c3d4`) stands in for the callsign, so a node keeps its colour everywhere.
 */
object TrackerPalette {
    val COLORS: List<Int> = listOf(0xFF3333FF.toInt(), 0xFF9900CC.toInt(), 0xFF006600.toInt(), 0xFFCC0000.toInt())

    fun colorFor(nodeId: String): Int = COLORS[nodeId.sumOf { it.code } % COLORS.size]
}

/**
 * The zoom levels aprs.to draws at, in Google/Leaflet zoom (256-px tiles). Trails from 9 (10 once the tail is longer
 * than 18 hours), dots from 11. MapLibre counts zoom on 512-px tiles, one level lower for the same scale; see
 * [MAPLIBRE_ZOOM_OFFSET].
 */
object TrackerZoom {
    const val TRAILS = 9f
    const val TRAILS_LONG_TAIL = 10f
    const val DOTS = 11f
    const val LONG_TAIL_MINUTES = 1080
    const val MAPLIBRE_ZOOM_OFFSET = 1f

    fun trails(tailMinutes: Int): Float = if (tailMinutes > LONG_TAIL_MINUTES) TRAILS_LONG_TAIL else TRAILS
}

/**
 * aprs.to's "packet heard" ripple: three rings, 150 ms apart, each gone by 800, 900 and 1000 ms. Shown for a fix heard
 * within [WINDOW_SECONDS], so an old fix on a map just opened does not ripple.
 */
object TrackerRipple {
    const val RING_COUNT = 3
    const val RING_STAGGER_MS = 150L
    const val FIRST_RING_END_MS = 800L
    const val RING_END_STEP_MS = 100L
    const val TOTAL_MS = 1_000L
    const val WINDOW_SECONDS = 5L

    /** Ring [index]'s opacity [elapsedMs] into the ripple: fading in from its start until it is removed. */
    @Suppress("MagicNumber")
    fun ringAlpha(index: Int, elapsedMs: Long): Float {
        val start = index * RING_STAGGER_MS
        val end = FIRST_RING_END_MS + index * RING_END_STEP_MS
        if (elapsedMs < start || elapsedMs >= end) return 0f
        // aprs.to fades each icon in over 2 s at 0.6 opacity and removes it well before that ends.
        return 0.6f * ((elapsedMs - start) / 2_000f).coerceIn(0.15f, 1f)
    }

    fun shouldRipple(lastReceivedSeconds: Long, nowSeconds: Long): Boolean =
        nowSeconds - lastReceivedSeconds in 0..WINDOW_SECONDS
}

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
package org.meshtastic.core.rfsim.ingest

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.Wgs84

/** A receiver position fix at [timeMs]. */
data class TimedFix(val timeMs: Long, val position: LatLon)

enum class InterpolationStatus {
    OK,
    GAP_TOO_LARGE,
    NO_BRACKET,
}

/** [position] at the requested time; [speedMps] is the mean speed over the bracketing pair. */
data class Interpolation(val status: InterpolationStatus, val position: LatLon?, val speedMps: Double?)

/**
 * Time-aware receiver position from TRACK fixes: linear in time along the WGS84 geodesic between the two fixes that
 * bracket the requested time (Vincenty inverse, then direct at the time fraction). Only done when the bracket is no
 * longer than the configured gap; otherwise the status says why and no position is invented.
 */
class TrackInterpolator(fixes: List<TimedFix>) {
    private val fixes = fixes.sortedBy { it.timeMs }
    private val times = LongArray(this.fixes.size) { this.fixes[it].timeMs }

    fun at(timeMs: Long, maxGapMs: Long): Interpolation {
        val i = times.binarySearch(timeMs)
        return if (i >= 0) exact(i) else bracketed(-(i + 1), timeMs, maxGapMs)
    }

    private fun exact(i: Int): Interpolation {
        val speed =
            when {
                i > 0 -> speed(fixes[i - 1], fixes[i])
                i + 1 < fixes.size -> speed(fixes[i], fixes[i + 1])
                else -> null
            }
        return Interpolation(InterpolationStatus.OK, fixes[i].position, speed)
    }

    @Suppress("ReturnCount")
    private fun bracketed(insertion: Int, timeMs: Long, maxGapMs: Long): Interpolation {
        if (insertion == 0 || insertion >= fixes.size) return Interpolation(InterpolationStatus.NO_BRACKET, null, null)
        val a = fixes[insertion - 1]
        val b = fixes[insertion]
        val gap = b.timeMs - a.timeMs
        if (gap > maxGapMs) return Interpolation(InterpolationStatus.GAP_TOO_LARGE, null, speed(a, b))
        val inverse = Wgs84.inverse(a.position, b.position)
        val fraction = (timeMs - a.timeMs).toDouble() / gap
        val position =
            if (inverse.distanceM == 0.0) {
                a.position
            } else {
                Wgs84.direct(a.position, inverse.initialBearingDeg, inverse.distanceM * fraction)
            }
        return Interpolation(InterpolationStatus.OK, position, inverse.distanceM * MS_PER_S / gap)
    }

    companion object {
        private const val MS_PER_S = 1000.0

        /** Mean speed between two fixes, m/s; null for simultaneous fixes. */
        fun speed(a: TimedFix, b: TimedFix): Double? {
            val dt = b.timeMs - a.timeMs
            return if (dt <= 0) null else Wgs84.distanceM(a.position, b.position) * MS_PER_S / dt
        }
    }
}

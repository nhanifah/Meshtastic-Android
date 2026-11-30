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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor

/**
 * Motion checks per segment: implied speed between consecutive measured positions (a jump faster than
 * [QcConfig.maxSpeedMps] is a GPS outlier and is left out of the track), time-interpolated receiver position and speed
 * for every packet event, stationary/moving classification, repeated identical locations.
 */
internal object QcMotion {
    private const val MIN_DT_MS = 1000L
    private const val MS_PER_S = 1000.0

    /** Metres per degree of latitude (mean, WGS84); only used to size the ~1 m repeated-location cell. */
    private const val M_PER_DEG_LAT = 111_320.0

    fun run(work: List<QcWork>, config: QcConfig) {
        work
            .groupBy { it.m.sessionId to it.m.segmentId }
            .values
            .forEach { segment ->
                speedOutliers(segment, config)
                val fixes =
                    segment
                        .filter { it.m.kind == RowKind.TRACK && QcFlag.UNREALISTIC_SPEED !in it.flags }
                        .mapNotNull { w -> fix(w) }
                val track = TrackInterpolator(fixes)
                segment.filter { it.m.kind != RowKind.TRACK }.forEach { place(it, track, config) }
            }
        repeatedLocations(work, config)
    }

    private fun speedOutliers(segment: List<QcWork>, config: QcConfig) {
        var previous: QcWork? = null
        segment
            .filter { !it.m.positionInferred && it.m.receiverPosition != null && it.m.timestampMs != null }
            .sortedWith(compareBy({ it.m.timestampMs }, { it.m.recordIndex }))
            .forEach { w ->
                val p = previous
                val speed = p?.let { impliedSpeed(it, w) }
                if (w.m.kind == RowKind.TRACK) {
                    w.speedMps = speed
                    w.mobility = mobility(speed, config)
                }
                if (speed != null && speed > config.maxSpeedMps) w.flags += QcFlag.UNREALISTIC_SPEED else previous = w
            }
    }

    private fun fix(w: QcWork): TimedFix? {
        val t = w.m.timestampMs
        val p = w.m.receiverPosition
        return if (t == null || p == null) null else TimedFix(t, p)
    }

    private fun impliedSpeed(a: QcWork, b: QcWork): Double {
        val fa = checkNotNull(fix(a))
        val fb = checkNotNull(fix(b))
        val dt = maxOf(fb.timeMs - fa.timeMs, MIN_DT_MS)
        return Wgs84.distanceM(fa.position, fb.position) * MS_PER_S / dt
    }

    /** Rows without time get no interpolation (they already carry NO_TIMESTAMP). */
    private fun place(w: QcWork, track: TrackInterpolator, config: QcConfig) {
        val time = w.m.timestampMs ?: return
        val r = track.at(time, config.maxInterpolationGapMs)
        when (r.status) {
            InterpolationStatus.OK -> {
                w.interpolated = r.position
                w.speedMps = r.speedMps
                w.mobility = mobility(r.speedMps, config)
            }

            InterpolationStatus.GAP_TOO_LARGE -> w.flags += QcFlag.INTERPOLATION_GAP_TOO_LARGE

            InterpolationStatus.NO_BRACKET -> w.flags += QcFlag.NO_TRACK_BRACKET
        }
    }

    private fun mobility(speedMps: Double?, config: QcConfig): Mobility = when {
        speedMps == null -> Mobility.UNKNOWN
        speedMps < config.stationarySpeedMps -> Mobility.STATIONARY
        else -> Mobility.MOVING
    }

    private fun repeatedLocations(work: List<QcWork>, config: QcConfig) {
        work
            .filter { it.m.kind.isPacketEvent }
            .mapNotNull { w -> w.m.receiverPosition?.let { cellKey(it, config.repeatedLocationCellM) to w } }
            .groupBy({ it.first }, { it.second })
            .values
            .filter { it.size >= config.repeatedLocationMinCount }
            .forEach { same -> same.forEach { it.flags += QcFlag.REPEATED_LOCATION } }
    }

    private fun cellKey(p: LatLon, cellM: Double): Pair<Long, Long> {
        val latStep = cellM / M_PER_DEG_LAT
        val lonStep = latStep / maxOf(cos(p.latitude * PI / HALF_TURN_DEG), MIN_COS)
        return floor(p.latitude / latStep).toLong() to floor(p.longitude / lonStep).toLong()
    }

    private const val HALF_TURN_DEG = 180.0
    private const val MIN_COS = 1e-6
}

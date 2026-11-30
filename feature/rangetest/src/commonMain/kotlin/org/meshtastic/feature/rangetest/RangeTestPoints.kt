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
package org.meshtastic.feature.rangetest

import org.meshtastic.core.database.entity.RangeTestSampleEntity
import org.meshtastic.core.database.entity.RangeTestSampleKind
import org.meshtastic.core.ui.util.RangeTestLatLng
import org.meshtastic.core.ui.util.RangeTestMapData
import org.meshtastic.core.ui.util.RangeTestMapPin
import org.meshtastic.core.ui.util.RangeTestMapPoint
import org.meshtastic.core.ui.util.RangeTestPointClass

/** How the session map shows the measurements. */
enum class RangeTestMapView {
    /** Interpolated signal surface (the original view). */
    HEATMAP,

    /** One symbol per observation: received by signal band and hop class, missed as a loss ring. */
    POINTS,

    /** The engine's prediction layers for this session (started by the user; may download terrain). */
    PREDICTION,
}

/** The measurement-points view: every received / missed sample as one classified, coloured point. */
object RangeTestPoints {
    /** Loss marker colour: purple, outside the green-to-red signal scale so a loss never reads as a weak reception. */
    const val MISSED_ARGB: Int = 0xFF8E24AA.toInt()

    /**
     * A reception without a value on the chosen metric (e.g. no RSSI in the file): neutral grey, not a guessed band.
     */
    const val UNMEASURED_ARGB: Int = 0xFF9E9E9E.toInt()

    /** The point class of a sample, or null for route fixes and anything that is not a packet event. */
    fun classOf(sample: RangeTestSampleEntity): RangeTestPointClass? = when (sample.kind) {
        RangeTestSampleKind.MISSED -> RangeTestPointClass.MISSED

        RangeTestSampleKind.RECEIVED ->
            when (val hops = sample.hops) {
                null -> RangeTestPointClass.UNKNOWN_HOPS
                0 -> RangeTestPointClass.DIRECT
                else -> if (hops > 0) RangeTestPointClass.RELAYED else RangeTestPointClass.UNKNOWN_HOPS
            }

        else -> null
    }

    fun colorOf(sample: RangeTestSampleEntity, metric: RangeTestMetric): Int {
        if (sample.kind == RangeTestSampleKind.MISSED) return MISSED_ARGB
        val value =
            when (metric) {
                RangeTestMetric.SNR -> sample.snr
                RangeTestMetric.RSSI -> sample.rssi?.toFloat()
            }
        return value?.let { RangeTestSignal.band(metric, it).argb } ?: UNMEASURED_ARGB
    }

    fun points(
        samples: List<RangeTestSampleEntity>,
        metric: RangeTestMetric,
        hidden: Set<RangeTestPointClass>,
    ): List<RangeTestMapPoint> = samples.mapNotNull { sample ->
        val pointClass = classOf(sample)?.takeIf { it !in hidden } ?: return@mapNotNull null
        RangeTestMapPoint(sample.latitude, sample.longitude, pointClass, colorOf(sample, metric))
    }

    /** Counts per class, for the legend (shown whether or not a class is hidden). */
    fun counts(samples: List<RangeTestSampleEntity>): Map<RangeTestPointClass, Int> =
        samples.mapNotNull(::classOf).groupingBy { it }.eachCount()

    fun mapData(
        samples: List<RangeTestSampleEntity>,
        sender: RangeTestMapPin?,
        settings: RangeTestMapSettings,
    ): RangeTestMapData = RangeTestMapData(
        points = points(samples, settings.metric, settings.hiddenClasses),
        track =
        if (settings.showRoute) {
            samples
                .filter { it.kind == RangeTestSampleKind.TRACK }
                .map { RangeTestLatLng(it.latitude, it.longitude) }
        } else {
            emptyList()
        },
        sender = sender,
    )
}

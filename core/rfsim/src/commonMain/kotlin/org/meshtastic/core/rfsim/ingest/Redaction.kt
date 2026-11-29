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

import kotlinx.serialization.Serializable
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.Wgs84
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.round

/** How positions are protected in an export. Redaction is an export step only, never part of normalization. */
@Serializable
sealed interface RedactionMode {
    /** Positions unchanged. */
    @Serializable data object Exact : RedactionMode

    /** Every coordinate rounded to [decimals] decimal degrees (3 ≈ 110 m, 2 ≈ 1.1 km of latitude). */
    @Serializable data class RoundCoordinates(val decimals: Int) : RedactionMode

    /** No individual points: per-cell aggregates on a global grid of about [cellM] metres (anchored at 0°, 0°). */
    @Serializable data class GridAggregation(val cellM: Double) : RedactionMode

    /**
     * Drops every measurement whose position (native or interpolated) is within [radiusM] of any of [centers], and of
     * the first and last positioned measurement when [includeStartEnd] (where a trip usually begins: home, office).
     */
    @Serializable
    data class PrivacyZone(val centers: List<LatLon>, val radiusM: Double, val includeStartEnd: Boolean = true) :
        RedactionMode
}

/** One grid cell of a [RedactionMode.GridAggregation] export. */
@Serializable
data class GridCellSummary(
    val center: LatLon,
    val rows: Int,
    val received: Int,
    val missed: Int,
    val track: Int,
    val rssiMedianDbm: Double?,
    val snrMedianDb: Double?,
)

@Serializable
data class RedactedExport(
    val mode: RedactionMode,
    val measurements: List<RFMeasurement>,
    val cells: List<GridCellSummary>,
    val droppedCount: Int,
)

/**
 * Privacy redaction for exports. Coordinates are also replaced in [RFMeasurement.rawRow] so the original text does not
 * leak. The transmitter position lives in the session metadata and is not touched here; calculated distance and bearing
 * to a known transmitter still constrain a position, so the zone mode drops whole measurements.
 */
object Redaction {
    /** Metres per degree of latitude (mean); sizes the grid cells only. */
    private const val M_PER_DEG_LAT = 111_320.0
    private const val HALF = 0.5
    private const val TEN = 10.0
    private const val HALF_TURN_DEG = 180.0

    fun apply(measurements: List<RFMeasurement>, mode: RedactionMode): RedactedExport = when (mode) {
        RedactionMode.Exact -> RedactedExport(mode, measurements, emptyList(), 0)

        is RedactionMode.RoundCoordinates -> {
            val f = TEN.pow(mode.decimals)
            RedactedExport(mode, measurements.map { m -> move(m) { round(it * f) / f } }, emptyList(), 0)
        }

        is RedactionMode.GridAggregation -> RedactedExport(mode, emptyList(), grid(measurements, mode.cellM), 0)

        is RedactionMode.PrivacyZone -> zone(measurements, mode)
    }

    private fun move(m: RFMeasurement, f: (Double) -> Double): RFMeasurement {
        fun LatLon.r() = LatLon(f(latitude), f(longitude))
        val raw = m.rawRow.toMutableMap()
        for (key in listOf(RangeTestColumns.LATITUDE, RangeTestColumns.LONGITUDE)) {
            raw.keys
                .filter { it.lowercase() == key }
                .forEach { k ->
                    raw[k] = raw[k]?.toDoubleOrNull()?.let { f(it).toString() }
                }
        }
        return m.copy(
            receiverPosition = m.receiverPosition?.r(),
            interpolatedPosition = m.interpolatedPosition?.r(),
            rawRow = raw,
        )
    }

    private fun zone(measurements: List<RFMeasurement>, mode: RedactionMode.PrivacyZone): RedactedExport {
        val order = compareBy<RFMeasurement>({ it.timestampMs }, { it.recordIndex })
        val positioned = measurements.filter { it.receiverPosition != null }.sortedWith(order)
        val centers =
            mode.centers +
                if (mode.includeStartEnd) {
                    listOfNotNull(positioned.firstOrNull()?.receiverPosition, positioned.lastOrNull()?.receiverPosition)
                } else {
                    emptyList()
                }
        val kept = measurements.filter { m ->
            listOfNotNull(m.receiverPosition, m.interpolatedPosition).none { p ->
                centers.any { Wgs84.distanceM(it, p) <= mode.radiusM }
            }
        }
        return RedactedExport(mode, kept, emptyList(), measurements.size - kept.size)
    }

    private fun grid(measurements: List<RFMeasurement>, cellM: Double): List<GridCellSummary> {
        val latStep = cellM / M_PER_DEG_LAT
        return measurements
            .mapNotNull { m -> m.bestPosition?.let { cellCenter(it, latStep) to m } }
            .groupBy({ it.first }, { it.second })
            .map { (center, rows) ->
                val got = rows.filter { it.kind == RowKind.RECEIVED }
                GridCellSummary(
                    center = center,
                    rows = rows.size,
                    received = got.size,
                    missed = rows.count { it.kind == RowKind.MISSED },
                    track = rows.count { it.kind == RowKind.TRACK },
                    rssiMedianDbm =
                    got.mapNotNull { it.rssiDbm }
                        .sorted()
                        .takeIf { it.isNotEmpty() }
                        ?.let { SummaryStats.quantile(it, HALF) },
                    snrMedianDb =
                    got.mapNotNull { it.snrDb }
                        .sorted()
                        .takeIf { it.isNotEmpty() }
                        ?.let { SummaryStats.quantile(it, HALF) },
                )
            }
            .sortedWith(compareBy({ it.center.latitude }, { it.center.longitude }))
    }

    private fun cellCenter(p: LatLon, latStep: Double): LatLon {
        val row = floor(p.latitude / latStep)
        val centerLat = (row + HALF) * latStep
        val lonStep = latStep / maxOf(cos(centerLat * PI / HALF_TURN_DEG), latStep)
        val col = floor(p.longitude / lonStep)
        return LatLon(centerLat, (col + HALF) * lonStep)
    }
}

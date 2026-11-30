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
import org.meshtastic.core.rfsim.geo.Wgs84
import kotlin.math.floor

/** One distance band of the PDR / RSSI / SNR vs distance series. */
@Serializable
data class DistanceSeriesPoint(
    val lowerM: Double,
    val upperM: Double,
    val packetEvents: Int,
    val received: Int,
    val pdr: Double?,
    val rssiMedianDbm: Double?,
    val snrMedianDb: Double?,
)

/**
 * Dashboard numbers for a set of measurements. PDR is the observed end-to-end PDR (see [PdrCalculator]); RSSI/SNR use
 * RECEIVED rows only; route distance and speeds use TRACK fixes on the WGS84 ellipsoid, per segment, without the fixes
 * QC flagged as unrealistic jumps.
 */
@Serializable
data class SessionStatistics(
    val totalRows: Int,
    val kindCounts: Map<RowKind, Int>,
    val packetEvents: Int,
    val uniqueSeqs: Int,
    val duplicateRows: Int,
    val conflicts: Int,
    val segmentCount: Int,
    val minSeq: Long?,
    val maxSeq: Long?,
    val observedPdr: PdrEstimate,
    val directCandidates: Int,
    val relayedCandidates: Int,
    val hopsUnknownReceived: Int,
    val receivedHops: Map<Int, Int>,
    val rssiDbm: SummaryStats?,
    val snrDb: SummaryStats?,
    val reportedDistanceM: SummaryStats?,
    val calculatedDistanceM: SummaryStats?,
    val gpsAccuracyM: SummaryStats?,
    val gpsAccuracyMissing: Int,
    val locationSources: Map<String, Int>,
    val firstMs: Long?,
    val lastMs: Long?,
    /** False for sources without time (KML): duration, speeds and time bins are then not available (null/empty). */
    val timestampsAvailable: Boolean,
    val durationS: Double?,
    val routeDistanceM: Double,
    val speedMps: SummaryStats?,
    val distanceSeries: List<DistanceSeriesPoint>,
) {
    companion object {
        private const val MS_PER_S = 1000.0
        private const val DEFAULT_BIN_M = 250.0

        fun of(
            measurements: List<RFMeasurement>,
            pdr: PdrReport? = null,
            distanceBinM: Double = DEFAULT_BIN_M,
        ): SessionStatistics {
            val report = pdr ?: PdrCalculator.compute(measurements)
            val packets = measurements.filter { it.kind.isPacketEvent }
            val received = measurements.filter { it.kind == RowKind.RECEIVED }
            val first = measurements.mapNotNull { it.timestampMs }.minOrNull()
            val last = measurements.mapNotNull { it.timestampMs }.maxOrNull()
            val seqs = packets.mapNotNull { it.seqUnwrapped }
            val track = trackStats(measurements)
            return SessionStatistics(
                totalRows = measurements.size,
                kindCounts = measurements.groupingBy { it.kind }.eachCount(),
                packetEvents = packets.size,
                uniqueSeqs =
                packets
                    .mapNotNull { m -> m.seqUnwrapped?.let { Triple(m.sessionId, m.segmentId, it) } }
                    .toSet()
                    .size,
                duplicateRows = report.segments.sumOf { it.duplicates },
                conflicts = report.segments.sumOf { it.conflicts },
                segmentCount = measurements.map { it.sessionId to it.segmentId }.toSet().size,
                minSeq = seqs.minOrNull(),
                maxSeq = seqs.maxOrNull(),
                observedPdr = report.overall,
                directCandidates = received.count { it.linkAttribution == LinkAttribution.DIRECT_CANDIDATE },
                relayedCandidates = received.count { it.linkAttribution == LinkAttribution.RELAYED_CANDIDATE },
                hopsUnknownReceived = received.count { it.hops == null },
                receivedHops =
                received
                    .mapNotNull { it.hops }
                    .groupingBy { it }
                    .eachCount()
                    .entries
                    .sortedBy { it.key }
                    .associate { it.key to it.value },
                rssiDbm = SummaryStats.of(received.mapNotNull { it.rssiDbm }),
                snrDb = SummaryStats.of(received.mapNotNull { it.snrDb }),
                reportedDistanceM = SummaryStats.of(packets.mapNotNull { it.reportedDistanceM }),
                calculatedDistanceM = SummaryStats.of(packets.mapNotNull { it.calculatedDistanceM }),
                gpsAccuracyM = SummaryStats.of(measurements.mapNotNull { it.gpsAccuracyM }),
                gpsAccuracyMissing = measurements.count { it.gpsAccuracyM == null },
                locationSources = measurements.groupingBy { it.locationSource.orEmpty() }.eachCount(),
                firstMs = first,
                lastMs = last,
                timestampsAvailable = first != null,
                durationS = if (first == null || last == null) null else (last - first) / MS_PER_S,
                routeDistanceM = track.first,
                speedMps = SummaryStats.of(track.second),
                distanceSeries = series(packets, distanceBinM),
            )
        }

        /** Route length (m, in TRACK order) and per-pair speeds (m/s, only between timed fixes), per segment. */
        private fun trackStats(measurements: List<RFMeasurement>): Pair<Double, List<Double>> {
            var route = 0.0
            val speeds = ArrayList<Double>()
            measurements
                .filter {
                    it.kind == RowKind.TRACK && it.receiverPosition != null && QcFlag.UNREALISTIC_SPEED !in it.qcFlags
                }
                .groupBy { it.sessionId to it.segmentId }
                .values
                .forEach { fixes ->
                    fixes.sortedWith(
                        compareBy({ it.timestampMs }, { it.recordIndex }),
                    ).zipWithNext().forEach { (a, b) ->
                        route += Wgs84.distanceM(checkNotNull(a.receiverPosition), checkNotNull(b.receiverPosition))
                        pairSpeed(a, b)?.let { speeds += it }
                    }
                }
            return route to speeds
        }

        private fun pairSpeed(a: RFMeasurement, b: RFMeasurement): Double? {
            val ta = a.timestampMs
            val tb = b.timestampMs
            val pa = a.receiverPosition
            val pb = b.receiverPosition
            if (ta == null || tb == null || pa == null || pb == null) return null
            return TrackInterpolator.speed(TimedFix(ta, pa), TimedFix(tb, pb))
        }

        private fun series(packets: List<RFMeasurement>, binM: Double): List<DistanceSeriesPoint> = packets
            .mapNotNull { m -> m.bestDistanceM?.let { floor(it / binM) to m } }
            .groupBy({ it.first }, { it.second })
            .entries
            .sortedBy { it.key }
            .map { (i, rows) ->
                val got = rows.filter { it.kind == RowKind.RECEIVED }
                val rssi = got.mapNotNull { it.rssiDbm }.sorted()
                val snr = got.mapNotNull { it.snrDb }.sorted()
                DistanceSeriesPoint(
                    lowerM = i * binM,
                    upperM = (i + 1) * binM,
                    packetEvents = rows.size,
                    received = got.size,
                    pdr = got.size.toDouble() / rows.size,
                    rssiMedianDbm = rssi.takeIf { it.isNotEmpty() }?.let { SummaryStats.quantile(it, HALF) },
                    snrMedianDb = snr.takeIf { it.isNotEmpty() }?.let { SummaryStats.quantile(it, HALF) },
                )
            }

        private const val HALF = 0.5
    }
}

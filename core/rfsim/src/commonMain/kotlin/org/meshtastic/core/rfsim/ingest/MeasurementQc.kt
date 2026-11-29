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

/**
 * QC thresholds. All are heuristics chosen for handheld LoRa range tests and are configurable; none is a physical
 * constant.
 * - GPS accuracy: phone-reported 68 % horizontal radius (Android `Location.getAccuracy`), metres.
 * - [maxSpeedMps] 70 m/s (252 km/h) is above any road vehicle in a range test; a faster implied jump is a GPS outlier.
 * - [stationarySpeedMps] 0.5 m/s separates standing from walking (walking ≈ 1.4 m/s).
 * - [maxInterpolationGapMs]: the recorder writes a TRACK fix at least every 30 s, so a 60 s bracket is still one or two
 *   fixes; longer gaps are flagged instead of interpolated.
 * - Distance mismatch tolerance =
 *   [distanceMismatchAbsM] + [distanceMismatchAccuracyK]·accuracy + [distanceMismatchRelative]·distance; the relative
 *   part covers sphere-vs-ellipsoid (≤ 0.56 %, Vincenty vs haversine at R = 6 371 km) and the 0.1 m rounding.
 * - [saturationRssiDbm]: very strong RSSI readings (close range) are flagged as possibly compressed; a receiver's RSSI
 *   reporting is only linear over part of its range. Flag only, never a rejection by default.
 * - Weights: accuracy factor = 1 / (1 + (accuracy / [accuracyScaleM])²), [unknownAccuracyFactor] when accuracy is not
 *   reported (RADIO fixes), times observation confidence, divided by the number of packet events in the same
 *   [spatialBinM] cell so a long stationary stop counts like one location.
 * - [transmitterSiteRadiusM] 250 m: when the session declares the receiver started or ended at the transmitter's site,
 *   the leading/trailing records stay within this radius of the TX until the receiver really leaves. Indoor GPS near a
 *   tower wanders 30–170 m (Jakarta sessions), and the run length is stable between 200 and 300 m there.
 */
private const val DEFAULT_SATURATION_RSSI_DBM = -35.0

@Serializable
data class QcConfig(
    val gpsAccuracyWarnM: Double = 20.0,
    val gpsAccuracyRejectM: Double = 100.0,
    val maxSpeedMps: Double = 70.0,
    val stationarySpeedMps: Double = 0.5,
    val maxInterpolationGapMs: Long = 60_000,
    val distanceMismatchAbsM: Double = 25.0,
    val distanceMismatchAccuracyK: Double = 2.0,
    val distanceMismatchRelative: Double = 0.006,
    val saturationRssiDbm: Double = DEFAULT_SATURATION_RSSI_DBM,
    val repeatedLocationMinCount: Int = 5,
    val repeatedLocationCellM: Double = 1.0,
    val spatialBinM: Double = 25.0,
    val accuracyScaleM: Double = 10.0,
    val unknownAccuracyFactor: Double = 0.7,
    val metadataIncompleteScore: Double = 0.5,
    val transmitterSiteRadiusM: Double = 250.0,
    val rejectFlags: Set<QcFlag> =
        setOf(QcFlag.POSITION_MISSING, QcFlag.GPS_ACCURACY_REJECT, QcFlag.UNREALISTIC_SPEED, QcFlag.UNKNOWN_KIND),
)

@Serializable
data class QcResult(
    val measurements: List<RFMeasurement>,
    val flagCounts: Map<QcFlag, Int>,
    val rejectedCount: Int,
    val calibrationEligibleCount: Int,
    val segments: List<SegmentInfo>,
    val metadata: MetadataCompleteness,
)

/** Mutable per-measurement QC state while the checks run. */
internal class QcWork(val m: RFMeasurement) {
    val flags: MutableSet<QcFlag> = m.qcFlags.toMutableSet()
    var interpolated: LatLon? = null
    var speedMps: Double? = null
    var mobility: Mobility = Mobility.UNKNOWN
    var weight: Double = 0.0
    var rejected: Boolean = false

    val position: LatLon?
        get() = if (m.positionInferred) interpolated ?: m.receiverPosition else m.receiverPosition
}

/**
 * Quality control: flags, rejection and weights. Never deletes or edits a native value: the output has the same
 * measurements in the same order, with [RFMeasurement.qcFlags], weights, mobility and interpolated positions set.
 */
object MeasurementQc {
    fun run(
        measurements: List<RFMeasurement>,
        config: QcConfig = QcConfig(),
        session: MeasurementSession? = null,
    ): QcResult {
        val work = measurements.map { QcWork(it) }
        val metadata = SessionMetadata.completeness(session)
        QcSequenceChecks.run(work)
        QcMotion.run(work, config)
        QcSignalChecks.run(work, config, metadata)
        QcSiteDwell.run(work, config, session)
        work.forEach { it.rejected = it.flags.any { f -> f in config.rejectFlags } }
        SpatialWeights.assign(work, config)
        val out = work.map { finish(it) }
        val counts = HashMap<QcFlag, Int>()
        out.forEach { m -> m.qcFlags.forEach { counts[it] = (counts[it] ?: 0) + 1 } }
        return QcResult(
            measurements = out,
            flagCounts = counts,
            rejectedCount = out.count { it.qcRejected },
            calibrationEligibleCount = out.count { it.calibrationEligible },
            segments = SessionSegmenter.segments(out),
            metadata = metadata,
        )
    }

    private fun finish(w: QcWork): RFMeasurement {
        val m = w.m
        val eligible =
            m.kind == RowKind.RECEIVED &&
                m.linkAttribution == LinkAttribution.DIRECT_CANDIDATE &&
                m.rssiDbm != null &&
                m.calculatedDistanceM != null &&
                QcFlag.AT_TRANSMITTER_SITE !in w.flags &&
                !w.rejected
        return m.copy(
            qcFlags = w.flags.toSet(),
            qcWeight = w.weight,
            qcRejected = w.rejected,
            mobility = w.mobility,
            interpolatedPosition = w.interpolated,
            speedMps = w.speedMps,
            calibrationEligible = eligible,
        )
    }
}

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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NormalizerAndQcTest {
    @Suppress("LongParameterList")
    private fun row(
        time: Long,
        kind: String,
        seq: Long?,
        lat: Double,
        lon: Double,
        rssi: Double? = null,
        hops: Int? = null,
    ) = MeshtasticRangeTestRow(
        lineNumber = time,
        recordIndex = time,
        timeMillis = time,
        kind = RowKind.of(kind),
        rawKind = kind,
        seq = seq,
        latitude = lat,
        longitude = lon,
        accuracyM = 5.0,
        locationSource = "PHONE",
        rssiDbm = rssi,
        snrDb = rssi?.let { 0.0 },
        hops = hops,
        distanceM = null,
        rawRow = emptyMap(),
    )

    @Test
    fun missedHasNoSignalAndInferredFlags() {
        val ms = SyntheticFixture.measurements()
        val missed = ms.filter { it.kind == RowKind.MISSED }
        assertEquals(3, missed.size)
        missed.forEach {
            assertNull(it.rssiDbm)
            assertNull(it.snrDb)
            assertNull(it.hops)
            assertEquals(false, it.packetReceived)
            assertEquals(LinkAttribution.UNKNOWN, it.linkAttribution)
            assertTrue(it.timestampInferred && it.positionInferred)
            assertFalse(it.calibrationEligible)
        }
        assertTrue(ms.filter { it.kind == RowKind.TRACK }.all { it.packetReceived == null })
        assertTrue(ms.filter { it.kind == RowKind.TRACK }.all { it.linkAttribution == LinkAttribution.NOT_APPLICABLE })
    }

    @Test
    fun attributionAndEligibility() {
        val ms = SyntheticFixture.qc().measurements.filter { it.kind == RowKind.RECEIVED }
        val r21 = ms.single { it.seq == 21L }
        val r22 = ms.single { it.seq == 22L }
        val r24 = ms.filter { it.seq == 24L }
        assertEquals(LinkAttribution.DIRECT_CANDIDATE, r21.linkAttribution)
        assertTrue(r21.calibrationEligible)
        assertEquals(SyntheticFixture.TX_ID, r21.lastHopTxId)
        assertEquals(LinkAttribution.RELAYED_CANDIDATE, r22.linkAttribution)
        assertFalse(r22.calibrationEligible, "hops=1 is not direct-eligible")
        assertNull(r22.lastHopTxId)
        assertTrue(QcFlag.RELAYED_LAST_HOP in r22.qcFlags)
        r24.forEach {
            assertEquals(LinkAttribution.UNKNOWN, it.linkAttribution)
            assertTrue(QcFlag.HOPS_UNKNOWN in it.qcFlags)
        }
        assertEquals(-90.0, r21.rssiDbm)
        assertEquals("110.7", r21.rawRow["distance_m"])
    }

    @Test
    fun calculatedDistanceIsWgs84() {
        // Reference: parallel arc N·cosφ·Δλ (Snyder 1987, eq. 4-21) at φ = −6.2°, Δλ = 0.001° → 110.672 m on WGS84;
        // the geodesic differs from the parallel arc by < 1 mm at this length.
        val r21 = SyntheticFixture.measurements().single { it.seq == 21L }
        assertEquals(110.672, assertNotNull(r21.calculatedDistanceM), 0.005)
        assertEquals(90.0, assertNotNull(r21.bearingFromTxDeg), 0.01)
        assertNull(SyntheticFixture.measurements(session = null).first().calculatedDistanceM)
    }

    @Test
    fun segmentationAndSequenceFlags() {
        val qc = SyntheticFixture.qc()
        val ms = qc.measurements
        assertEquals(2, qc.segments.size)
        assertEquals(SegmentStart.SEQ_RESET, qc.segments[1].start)
        assertEquals(1, ms.single { it.seq == 1L }.segmentId)
        assertTrue(QcFlag.SEQ_RESET in ms.single { it.seq == 1L }.qcFlags)
        val r24 = ms.filter { it.seq == 24L }
        assertTrue(QcFlag.DUPLICATE_SEQ in r24[1].qcFlags)
        assertFalse(QcFlag.DUPLICATE_SEQ in r24[0].qcFlags)
        assertTrue(QcFlag.SEQ_CONFLICT in ms.single { it.seq == 23L && it.kind == RowKind.MISSED }.qcFlags)
        assertTrue(QcFlag.SEQ_REORDERED in ms.single { it.seq == 23L && it.kind == RowKind.RECEIVED }.qcFlags)
        assertTrue(QcFlag.OUT_OF_ORDER_ROW in ms.single { it.seq == 23L && it.kind == RowKind.MISSED }.qcFlags)
        val unknown = ms.single { it.kind == RowKind.UNKNOWN }
        assertTrue(unknown.qcRejected)
        assertEquals(15, ms.size, "QC never deletes")
        assertTrue(ms.zipWithNext().all { (a, b) -> (a.timestampMs ?: 0) <= (b.timestampMs ?: 0) })
    }

    @Test
    fun missedPositionInterpolatedFromTrack() {
        val missed = SyntheticFixture.qc().measurements.single { it.seq == 23L && it.kind == RowKind.MISSED }
        val p = assertNotNull(missed.interpolatedPosition)
        // 47 s lies 16/30 of the way from the 31 s fix (106.802) to the 61 s fix (106.803).
        assertEquals(106.802 + 0.001 * 16 / 30, p.longitude, 1e-7)
        assertEquals(-6.2, p.latitude, 1e-7)
        assertEquals(Mobility.MOVING, missed.mobility)
        assertEquals(110.672 / 30, assertNotNull(missed.speedMps), 1e-3)
        assertEquals(p, missed.bestPosition)
    }

    @Test
    fun interpolationGapAndSpeedOutlier() {
        val rows =
            listOf(
                row(0, "TRACK", null, 0.0, 0.0),
                row(10_000, "TRACK", null, 0.0, 0.0001),
                row(20_000, "TRACK", null, 0.0, 0.1), // 11 km in 10 s: GPS jump
                row(30_000, "TRACK", null, 0.0, 0.0002),
                row(200_000, "TRACK", null, 0.0, 0.0003),
                row(25_000, "RECEIVED", 1, 0.0, 0.00015, -80.0, 0),
                row(100_000, "RECEIVED", 2, 0.0, 0.00025, -80.0, 0),
            )
        val ms = MeasurementQc.run(RangeTestNormalizer.normalize(rows, null)).measurements
        val jump = ms.single { it.timestampMs == 20_000L }
        assertTrue(QcFlag.UNREALISTIC_SPEED in jump.qcFlags)
        assertTrue(jump.qcRejected)
        val r1 = ms.single { it.seq == 1L }
        val p1 = assertNotNull(r1.interpolatedPosition)
        assertEquals(0.000175, p1.longitude, 1e-9, "3/4 from the 10 s to the 30 s fix")
        val r2 = ms.single { it.seq == 2L }
        assertTrue(QcFlag.INTERPOLATION_GAP_TOO_LARGE in r2.qcFlags)
        assertNull(r2.interpolatedPosition)
        assertTrue(QcFlag.TX_POSITION_UNKNOWN in r2.qcFlags)
    }

    @Test
    fun distanceMismatchSaturationAndAccuracy() {
        val base = SyntheticFixture.rows()
        val tampered = base.map {
            if (it.seq == 21L) it.copy(distanceM = 500.0, rssiDbm = -20.0, accuracyM = 150.0) else it
        }
        val ms = MeasurementQc.run(RangeTestNormalizer.normalize(tampered, SyntheticFixture.session())).measurements
        val r21 = ms.single { it.seq == 21L }
        assertTrue(QcFlag.DISTANCE_MISMATCH in r21.qcFlags)
        assertTrue(QcFlag.POSSIBLE_SATURATION in r21.qcFlags)
        assertTrue(QcFlag.GPS_ACCURACY_REJECT in r21.qcFlags)
        assertFalse(r21.calibrationEligible)
        assertFalse(QcFlag.DISTANCE_MISMATCH in SyntheticFixture.qc().measurements.single { it.seq == 21L }.qcFlags)
    }

    @Test
    fun stationaryClusterDoesNotDominateWeights() {
        val stop = (0 until 50).map { row(1000L + it * 1000, "RECEIVED", 100L + it, 0.0, 0.0, -80.0, 0) }
        val away = row(100_000, "RECEIVED", 200, 0.0, 0.01, -80.0, 0)
        val ms = MeasurementQc.run(RangeTestNormalizer.normalize(stop + away, null)).measurements
        val stopWeight = ms.filter { it.receiverPosition == LatLon(0.0, 0.0) }.sumOf { it.qcWeight }
        val awayWeight = ms.single { it.seq == 200L }.qcWeight
        assertEquals(awayWeight, stopWeight, 1e-9)
        assertFalse(QcFlag.REPEATED_LOCATION in ms.single { it.seq == 200L }.qcFlags)
        assertTrue(ms.filter { (it.seq ?: 0) < 150 }.all { QcFlag.REPEATED_LOCATION in it.qcFlags })
    }

    @Test
    fun lateArrivalFarBackIsNotAReset() {
        val first = (1L..30L).filter { it != 5L }.map { row(it * 1000, "RECEIVED", it, 0.0, 0.0, -80.0, 0) }
        val late = row(31_000, "RECEIVED", 5, 0.0, 0.0, -80.0, 1)
        val restart = listOf(1L, 2L).map { row(40_000 + it * 1000, "RECEIVED", it, 0.0, 0.0, -80.0, 0) }
        val ms = MeasurementQc.run(RangeTestNormalizer.normalize(first + late + restart, null)).measurements
        val r5 = ms.single { it.timestampMs == 31_000L }
        assertEquals(0, r5.segmentId)
        assertTrue(QcFlag.SEQ_REORDERED in r5.qcFlags)
        assertEquals(1, ms.last().segmentId, "seq 1 already seen: a new run")
        assertTrue(QcFlag.SEQ_RESET in ms.single { it.segmentId == 1 && it.seq == 1L }.qcFlags)
    }
}
